import { el } from './core/dom';
import { isKey, openRollBreakdown, type LogEntry } from './chat';
import { STOCK_CARD_SELECTOR } from './shared-cards';
import type { ChatMessage, RollMessage } from './protocol';
import { toCssPx } from './ui-scale';
import { attachCommandSuggestions, type CommandSuggestion } from './dice-presets/suggestions';

/**
 * The chat log, composer, recipient picker, scroll ("Jump to latest", follow only at the bottom) and unread logic shared by the
 * player app (`app.ts`) and the DM chat page (`dm-chat.ts`). Cards come from the caller (`renderLogEntry` in both).
 */
export interface ChatLogState {
  log: LogEntry[];
  logCards: WeakMap<LogEntry, HTMLElement>;
  logEl: HTMLElement;
  logContent: HTMLElement;
  followChat: boolean;
  chatScrollTop: number;
  captureChatScroll(): void;
  restoreChatScroll(): void;
}

/** Disclosures that keep their open state when a card is re-rendered for an update. */
export const KEPT_DISCLOSURES = ['details.dm-actions'];

export const MAX_CHAT_ENTRIES = 300;

/**
 * Re-renders changed cards in place: new entries and `updatedEntry` get new cards, the others keep theirs. `shown` (the
 * player's chat filter) hides cards with the `chat-filtered` class: they stay in the log with their buttons, so showing them
 * again brings them back unchanged.
 */
export function renderChatLog(state: ChatLogState, visible: boolean, updatedEntry: LogEntry | undefined,
                              render: (entry: LogEntry) => HTMLElement, shown?: (entry: LogEntry) => boolean): void {
  state.captureChatScroll();
  const anchor = Array.from(state.logContent.children).find(child =>
    child.getBoundingClientRect().bottom > state.logEl.getBoundingClientRect().top);
  const anchorTop = anchor?.getBoundingClientRect().top;
  // A re-rendered roll keeps its open breakdown: reopened once the new card is in the log.
  const reopen: Element[] = [];
  const cards = state.log.map((e) => {
    let card = state.logCards.get(e);
    if (!card || e === updatedEntry) {
      const previous = card;
      card = render(e);
      if (previous) {
        for (const selector of KEPT_DISCLOSURES) {
          const oldDetails = previous.querySelector<HTMLDetailsElement>(selector);
          const newDetails = card.querySelector<HTMLDetailsElement>(selector);
          if (oldDetails && newDetails) newDetails.open = oldDetails.open;
        }
        const area = previous.querySelector('.roll-area.breakdown-open') && card.querySelector('.roll-area');
        if (area) reopen.push(area);
      }
      state.logCards.set(e, card);
      card.dataset.messageId = String(e.m.id);
      card.dataset.messageTs = String(e.m.ts);
      card.querySelector(STOCK_CARD_SELECTOR)?.dispatchEvent(new Event('refresh-stock'));
    }
    if (shown) card.classList.toggle('chat-filtered', !shown(e));
    return card;
  });
  const keep = new Set<Element>(cards);
  for (const child of Array.from(state.logContent.children)) if (!keep.has(child)) child.remove();
  cards.forEach((card, index) => {
    const current = state.logContent.children[index];
    if (current !== card) state.logContent.insertBefore(card, current ?? null);
  });
  for (const area of reopen) openRollBreakdown(area);
  if (!state.followChat && anchor?.isConnected && anchorTop !== undefined && visible) {
    // The rects are in viewport pixels, scrollTop in CSS pixels of the zoomed page (ui-scale.ts).
    state.chatScrollTop = state.logEl.scrollTop + toCssPx(anchor.getBoundingClientRect().top - anchorTop);
  }
  state.restoreChatScroll();
}

export interface RecipientOption { value: string; label: string }

export interface ChatPanelOptions {
  /** The card of one entry (`renderLogEntry` plus role-specific parts). */
  renderCard(entry: LogEntry): HTMLElement;
  /** Called with the trimmed text on Enter or Send; empty input is ignored. */
  submit(text: string): void | Promise<void>;
  placeholder: string;
  /** Recipients always listed first ("Everyone", and "Gamemaster" for players). */
  fixedRecipients: RecipientOption[];
  /** Controls placed beside the "To" recipient picker (the DM's secret-roll toggle). */
  recipientControls?: HTMLElement[];
  /** An inline status line under the composer (the DM page); players use toasts. */
  statusLine?: boolean;
  onUnreadChanged?(unread: boolean): void;
  /** The commands the composer suggests while a `/command` is typed (built-ins and dice presets). */
  commands?(): CommandSuggestion[];
}

export class ChatPanel implements ChatLogState {
  log: LogEntry[] = [];
  logCards = new WeakMap<LogEntry, HTMLElement>();
  readonly logEl = el('div', { class: 'log' });
  readonly logContent = el('div', { class: 'log-content' });
  followChat = true;
  chatScrollTop = 0;
  readonly latestButton = el('button', { type: 'button', class: 'chat-latest hidden' }, 'Jump to latest');
  readonly recipient: HTMLSelectElement;
  readonly input: HTMLInputElement;
  readonly sendButton = el('button', { class: 'primary' }, 'Send');
  readonly status = el('p', { class: 'chat-status hidden', role: 'status' });
  readonly element: HTMLElement;
  private visible = true;
  private unread = false;
  private resize?: ResizeObserver;

  constructor(private options: ChatPanelOptions) {
    this.recipient = el('select', { id: 'chat-recipient' },
      ...options.fixedRecipients.map(option => el('option', { value: option.value }, option.label)));
    this.recipient.setAttribute('aria-label', 'Message recipient');
    this.input = el('input', { type: 'text', placeholder: options.placeholder, maxLength: 500 });
    this.logEl.append(this.logContent);
    this.logEl.addEventListener('scroll', () => this.captureChatScroll());
    // Focus coming into the log from elsewhere scrolls its target into view: a closing dialog gives focus back to the card
    // button that opened it (the roll dialog of an attack's Damage button), which a new card may have pushed far up. A reader
    // who was following the latest message keeps following it; the scroll that focus caused is undone after it lands.
    this.logEl.addEventListener('focusin', event => {
      const from = (event as FocusEvent).relatedTarget as Node | null;
      if (!this.followChat || from && this.logEl.contains(from)) return;
      requestAnimationFrame(() => {
        this.followChat = true;
        this.restoreChatScroll();
      });
    });
    this.latestButton.addEventListener('click', () => {
      this.followChat = true;
      this.restoreChatScroll();
    });
    this.resize = new ResizeObserver(() => this.restoreChatScroll());
    this.resize.observe(this.logEl);
    this.resize.observe(this.logContent);
    // The last text sent from this composer, for Arrow Up (this page session only, never stored).
    let lastSent = '';
    const submit = () => {
      const text = this.input.value.trim();
      if (!text) return;
      lastSent = text;
      void options.submit(text);
    };
    this.sendButton.addEventListener('click', submit);
    // Enter sends (Shift+Enter too: the input is one line). `isKey` also matches JavaFX's WebView, which leaves `key` empty.
    // Arrow Up in an empty input brings back the last sent text (an open command list takes Arrow Up first); a draft stays.
    this.input.addEventListener('keydown', (e) => {
      const key = e as KeyboardEvent;
      if (isKey(key, 'Enter')) submit();
      else if (isKey(key, 'ArrowUp') && lastSent && !this.input.value) {
        key.preventDefault();
        this.input.value = lastSent;
        this.input.setSelectionRange(lastSent.length, lastSent.length);
        this.input.dispatchEvent(new Event('input'));
      }
    });
    const recipientLabel = el('label', { class: 'recipient' }, 'To', this.recipient);
    const composer = el('div', { class: 'composer' },
      options.recipientControls?.length
        ? el('div', { class: 'recipient-row' }, recipientLabel, ...options.recipientControls)
        : recipientLabel,
      el('div', { class: 'row' }, this.input, this.sendButton),
      ...(options.statusLine ? [this.status] : []));
    if (options.commands) attachCommandSuggestions(this.input, composer, options.commands);
    this.element = el('div', { class: 'chat-section' },
      el('div', { class: 'chat-history' }, this.logEl, this.latestButton), composer);
  }

  dispose(): void { this.resize?.disconnect(); }

  get isVisible(): boolean { return this.visible; }
  get isUnread(): boolean { return this.unread; }

  /** The log is on screen (player: Chat section open; DM: flyout or pop-out shown). Showing it marks the chat read. */
  setVisible(visible: boolean): void {
    if (this.visible && !visible && this.logEl.clientHeight) this.chatScrollTop = this.logEl.scrollTop;
    this.visible = visible;
    if (visible) {
      this.setUnread(false);
      this.restoreChatScroll();
    }
  }

  /** Clears the unread state and jumps to the latest message. */
  markRead(): void {
    this.setUnread(false);
    this.followChat = true;
    this.restoreChatScroll();
  }

  setUnread(unread: boolean): void {
    if (this.unread === unread) return;
    this.unread = unread;
    this.options.onUnreadChanged?.(unread);
  }

  /** A live message arrived: unread unless the log is on screen. */
  noteNewMessage(): void {
    if (!this.visible) this.setUnread(true);
  }

  render(updatedEntry?: LogEntry): void {
    renderChatLog(this, this.visible, updatedEntry, this.options.renderCard);
  }

  add(entry: LogEntry): void {
    this.noteNewMessage();
    this.log.push(entry);
    if (this.log.length > MAX_CHAT_ENTRIES) this.log.shift();
    this.render();
  }

  /** Replaces the whole log (history), following the latest message. */
  replace(entries: LogEntry[]): void {
    this.log = entries.slice(-MAX_CHAT_ENTRIES);
    this.followChat = true;
    this.render();
  }

  find(id: unknown, ts: unknown): LogEntry | undefined {
    return this.log.find(entry => String(entry.m.id) === String(id) && entry.m.ts === ts);
  }

  updateChat(message: ChatMessage, keep?: (previous: ChatMessage, next: ChatMessage) => ChatMessage): void {
    const entry = this.log.find(e => e.kind === 'chat' && e.m.id === message.id && e.m.ts === message.ts);
    if (entry?.kind !== 'chat') return;
    entry.m = keep ? keep(entry.m, message) : message;
    this.render(entry);
  }

  updateRoll(update: { id: unknown; ts: number } & Partial<RollMessage>): void {
    const entry = this.log.find(e => e.kind === 'roll' && String(e.m.id) === String(update.id) && e.m.ts === update.ts);
    if (entry?.kind !== 'roll') return;
    const { type: _type, ...fields } = update as typeof update & { type?: string };
    entry.m = { ...entry.m, ...fields, id: entry.m.id } as RollMessage;
    this.render(entry);
  }

  remove(id: unknown, ts: unknown): void {
    this.log = this.log.filter(entry => String(entry.m.id) !== String(id) || entry.m.ts !== ts);
    this.render();
  }

  /** Re-reads the transfer stock of shared cards (of one actor, or all). */
  refreshCardStock(actorId?: string): void {
    for (const entry of this.log) {
      if (entry.kind !== 'chat' || !entry.m.sharedCard || actorId !== undefined && entry.m.sharedCard.actorId !== actorId) continue;
      this.logCards.get(entry)?.querySelector(STOCK_CARD_SELECTOR)?.dispatchEvent(new Event('refresh-stock'));
    }
  }

  /** Fixed recipients plus `others`; a selected recipient who left stays selectable as "(offline)", disabled. */
  setRecipients(others: RecipientOption[]): void {
    const selected = this.recipient.value;
    const previousLabel = (Array.from(this.recipient.children) as HTMLOptionElement[])
      .find(option => option.value === selected)?.textContent ?? selected;
    const options = [...this.options.fixedRecipients, ...others].map(option => el('option', { value: option.value }, option.label));
    if (!options.some(o => o.value === selected)) {
      options.push(el('option', { value: selected, disabled: true }, `${previousLabel.replace(/ \(offline\)$/, '')} (offline)`));
    }
    this.recipient.replaceChildren(...options);
    this.recipient.value = selected;
  }

  /** The selected recipient id (undefined for Everyone), or `offline` when that player left. */
  selectedRecipient(): { toId?: string; offline: boolean } {
    const option = (Array.from(this.recipient.children) as HTMLOptionElement[]).find(o => o.value === this.recipient.value);
    return { toId: this.recipient.value || undefined, offline: option?.disabled === true };
  }

  showStatus(text: string | null, error = true): void {
    this.status.textContent = text ?? '';
    this.status.classList.toggle('hidden', !text);
    this.status.classList.toggle('error', !!text && error);
  }

  captureChatScroll(): void {
    if (!this.visible || !this.logEl.clientHeight || this.logEl.scrollTop === this.chatScrollTop) return;
    this.followChat = this.logEl.scrollHeight - this.logEl.scrollTop - this.logEl.clientHeight <= 8;
    this.chatScrollTop = this.logEl.scrollTop;
    this.updateLatestButton();
  }

  restoreChatScroll(): void {
    if (!this.visible || !this.logEl.clientHeight) return;
    this.logEl.scrollTop = this.followChat ? this.logEl.scrollHeight : this.chatScrollTop;
    this.chatScrollTop = this.logEl.scrollTop;
    this.updateLatestButton();
  }

  private updateLatestButton(): void {
    this.latestButton.classList.toggle('hidden', this.followChat);
  }
}
