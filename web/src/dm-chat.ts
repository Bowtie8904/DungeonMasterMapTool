import { timed } from './client-timings';
import { presetCommand, presetUsage, type DicePreset, type DicePresetList } from './dice-presets/model';
import { DicePresetStore } from './dice-presets/store';
import type { CommandSuggestion } from './dice-presets/suggestions';
import { el } from './core/dom';
import { closeRollBreakdown, renderLogEntry, setSourcePreviewHost, type LogEntry } from './chat';
import { ChatPanel } from './chat-panel';
import { iconButton } from './icons';
import { cardRequest, hostFetch } from './api';
import { startSession } from './core/session';
import { installHostTexts, retryTexts, sharedText } from './daggerheart/text-catalog';
import { backoffDelay } from './net';
import { randomId } from './random-id';
import type { ChatMessage, DmAppliedDamage, DmPlayerActions, RollMessage } from './protocol';
import { appliedDamageChips, applyDamageButton, applyDamageRequest, isPlayerDamageRoll, type DamageTargets } from './dm-apply-damage';
import type { SharedCard } from './shared-cards';

/**
 * The DM app's chat: the browser chat in the DM window's WebView, opened as `/?dm-chat=1#<token>` and talking
 * to the host's DM-chat socket (docs/DM_CHAT.md). The DM has no player controls: no roll, rest or action buttons, no
 * Grab, no drag and drop, no `chatActions` reports and no "Gamemaster" recipient.
 */

type HistoryMessage = ({ type: 'chat' } & ChatMessage) | ({ type: 'roll' } & RollMessage);
type Roster = { players: Array<{ playerId: string; playerName: string; connections: number }> };
export type DmServerMessage =
  | { type: 'dmChatHello'; sessionName?: string; campaignName?: string; historyLimit?: number }
  | ({ type: 'roster' } & Roster)
  | { type: 'dmHistory'; messages: HistoryMessage[] }
  | ({ type: 'chat' } & ChatMessage)
  | ({ type: 'roll' } & RollMessage)
  | { type: 'chatActions'; id: number; ts: number; players: DmPlayerActions[] }
  | { type: 'chatUpdate'; message: ChatMessage }
  | ({ type: 'rollUpdate'; id: number; ts: number } & Partial<RollMessage>)
  | { type: 'chatDeleted'; id: number; ts: number }
  | { type: 'chatCleared' }
  | { type: 'cardStock'; actorId: string }
  | ({ type: 'dicePresets' } & DicePresetList)
  | { type: 'dmResult'; reqId?: string | number; command: string; ok: boolean; error?: string }
  | ({ type: 'dmDamageTargets'; reqId?: string | number } & DamageTargets)
  | { type: 'dmDamage'; id: number; ts: number; applied: DmAppliedDamage[] }
  | { type: 'ping'; id: number }
  | { type: 'kicked'; reason?: string }
  | { type: 'error'; message: string };

/** The bridge object the host may inject as `window.dmChatHost` (JavaFX `JSObject.setMember`); every method is optional. */
export interface DmChatHostBridge {
  unreadChanged?(unread: boolean): void;
  secretRollChanged?(secret: boolean): void;
  /** Shows a source preview beside the chat: a JSON `SourcePreviewRequest` (chat.ts). The page shows none of its own. */
  showPreview?(request: string): void;
  /** Hides it: `immediate` for Escape or a click, otherwise after the host's short delay. */
  hidePreview?(immediate: boolean): void;
  /** Shows a roll breakdown beside the chat until `hideBreakdown`: a JSON `RollBreakdownRequest` (chat.ts). */
  showBreakdown?(request: string): void;
  hideBreakdown?(): void;
  /** Opens the Apply damage window for a player damage roll: a JSON `ApplyDamageRequest` (dm-apply-damage.ts). */
  openApplyDamage?(request: string): void;
}

/** Dispatched on `window` once `window.dmChat` exists; the DM app waits for it when the page is not ready yet. */
export const DM_CHAT_READY_EVENT = 'dmchatready';

/** `window.dmChat`: what the host calls (docs/DM_CHAT.md, "Bridge for the DM app"). */
export interface DmChatApi {
  setSecretRoll(secret: boolean): void;
  secretRoll(): boolean;
  onSecretRollChanged(callback: (secret: boolean) => void): void;
  setVisible(visible: boolean): void;
  markRead(): void;
  isUnread(): boolean;
  onUnreadChanged(callback: (unread: boolean) => void): void;
  focusInput(): void;
  /** The host closed the breakdown popup (Escape in it, the flyout hidden): the roll is no longer marked open. */
  closeBreakdown(): void;
}

export interface SocketLike {
  readyState: number;
  send(data: string): void;
  close(code?: number, reason?: string): void;
  onopen: ((event: unknown) => void) | null;
  onmessage: ((event: { data: unknown }) => void) | null;
  onclose: ((event: { code: number; reason?: string }) => void) | null;
}

export type DmCommand = Record<string, unknown> & { type: string };

const REACTION = /^\/reaction(?:\s|$)/i;

/**
 * `/reaction <trait> [difficulty]` (in either order) asks for a reaction roll and records the rolls made for it; `/reaction end`
 * ends the open one. The host checks the trait and the Difficulty's range.
 */
function reactionCommand(args: string): DmCommand | { error: string } {
  if (/^end$/i.test(args)) return { type: 'dmReaction', action: 'end' };
  const parsed = traitAndDifficulty(args);
  return parsed ? { type: 'dmReaction', ...parsed } : { error: sharedText('dmChat.command.reactionUsage') };
}

/** A trait word and an optional one- or two-digit Difficulty, in either order; null when the words are anything else. */
function traitAndDifficulty(args: string): { trait: string; difficulty?: number } | null {
  let trait: string | undefined;
  let difficulty: number | undefined;
  for (const word of args.split(/\s+/).filter(Boolean)) {
    if (/^\d{1,2}$/.test(word) && difficulty === undefined) difficulty = Number(word);
    else if (/^[a-z]+$/i.test(word) && trait === undefined) trait = word;
    else return null;
  }
  return trait === undefined ? null : { trait, ...difficulty !== undefined && { difficulty } };
}

/**
 * `/group <trait> [difficulty]` (in either order) starts a Group Action Roll; `/group end` ends the running one. The host checks
 * the trait and the Difficulty's range.
 */
function groupCommand(args: string): DmCommand | { error: string } {
  if (/^end$/i.test(args)) return { type: 'dmGroup', action: 'end' };
  const parsed = traitAndDifficulty(args);
  return parsed ? { type: 'dmGroup', ...parsed } : { error: sharedText('dmChat.command.groupUsage') };
}

/** Parses the composer text into one DM command (protocol "Page to server"), or a local error. */
export function dmCommand(text: string, toId: string | undefined, secretRoll: boolean,
                          presets: readonly DicePreset[] = []): DmCommand | { error: string } {
  const command = (name: string) => new RegExp(`^${name}(?:\\s|$)`, 'i').test(text);
  const rest = (name: string) => text.slice(name.length).trim();
  const to = toId ? { toId } : {};
  if (REACTION.test(text)) return reactionCommand(rest('/reaction'));
  if (command('/group')) return groupCommand(rest('/group'));
  if (command('/gold')) {
    const amount = rest('/gold');
    if (!/^\d{1,9}$/.test(amount) || Number(amount) <= 0) return { error: sharedText('dmChat.command.goldUsage') };
    return { type: 'dmGold', amount: Number(amount), ...to };
  }
  // A dice preset (`/forage "dark swamp" 2`): the host resolves and throws it. The secret-roll toggle applies.
  const preset = presetCommand(text, presets);
  if (preset) return 'error' in preset ? preset : { type: 'dmRoll', ...preset, secret: secretRoll, ...to };
  for (const name of ['/secret', '/sr', '/roll', '/r']) {
    if (command(name)) {
      const expression = rest(name);
      if (!expression) return { error: sharedText('dmChat.command.diceRequired') };
      return { type: 'dmRoll', expression, secret: name === '/secret' || name === '/sr' || secretRoll, ...to };
    }
  }
  if (command('/em')) return { type: 'dmEmote', text: rest('/em'), ...to };
  return { type: 'dmChat', text, ...to };
}

/** The read-only "Player actions (n)" footer from the players' `chatActions` reports; null without actions. */
export function playerActionsFooter(players: DmPlayerActions[] | undefined): HTMLElement | null {
  const groups = (Array.isArray(players) ? players : []).filter(player => player.actions?.length);
  const count = groups.reduce((n, player) => n + player.actions.length, 0);
  if (!count) return null;
  const preview = groups.flatMap(player => player.actions.map(action =>
    `${player.name}: ${action.label}${action.disabled ? ' (unavailable)' : ''}`)).join('  ·  ');
  return el('details', { class: 'dm-actions' },
    el('summary', {}, el('span', { class: 'dm-actions-title' }, `Player actions (${count})`),
      el('span', { class: 'dm-actions-preview' }, preview)),
    ...groups.map(player => el('div', { class: 'dm-actions-player' },
      el('div', { class: 'dm-actions-owner' }, player.name),
      el('div', { class: 'dm-actions-labels' }, ...player.actions.map(action => {
        const label = el('span', { class: `dm-action-label${action.disabled ? ' unavailable' : ''}`,
          title: `${player.name}: ${action.label}${action.disabled ? ' (unavailable)' : ''}${action.detail?.trim() ? `\n${action.detail}` : ''}` },
        action.label);
        return label;
      })))));
}

const entryOf = (message: HistoryMessage): LogEntry =>
  message.type === 'roll' ? { kind: 'roll', m: message as RollMessage } : { kind: 'chat', m: message as ChatMessage };

export class DmChatPage {
  readonly element: HTMLElement;
  readonly chat: ChatPanel;
  readonly state = el('div', { class: 'dm-chat-state hidden', role: 'status' });
  readonly secretToggle: HTMLButtonElement;
  readonly api: DmChatApi;
  private socket: SocketLike | null = null;
  private secret = false;
  private secretListeners: Array<(secret: boolean) => void> = [];
  private unreadListeners: Array<(unread: boolean) => void> = [];
  private pending = new Map<string, string>();
  /** Requests that wait for their `dmResult` (Apply damage): the error, or undefined when it worked. */
  private requests = new Map<string, (error: string | undefined) => void>();
  private attempts = 0;
  private reconnectTimer: number | null = null;
  private stopped = false;
  /** The campaign's dice presets, typed as commands. */
  readonly presets = new DicePresetStore();

  constructor(private token: string, private createSocket: (url: string) => SocketLike,
              private host: () => DmChatHostBridge | undefined = () => undefined) {
    this.secretToggle = iconButton('eyeOff', 'Secret rolls: when enabled, players see ? instead of the numbers',
      () => this.changeSecretRoll(!this.secret, true));
    this.secretToggle.classList.add('chat-secret-toggle');
    this.chat = new ChatPanel({
      renderCard: entry => this.renderCard(entry),
      submit: text => this.submit(text),
      placeholder: 'Message, /em, /r 2d6+3, /sr 1d20, /coin, /reaction Agility 12, /group Agility 14 or /gold 500',
      commands: () => this.commands(),
      fixedRecipients: [{ value: '', label: 'Everyone' }],
      recipientControls: [this.secretToggle],
      statusLine: true,
      onUnreadChanged: unread => {
        this.host()?.unreadChanged?.(unread);
        for (const listener of this.unreadListeners) listener(unread);
      },
    });
    this.changeSecretRoll(false, false);
    // The WebView is only 320 px wide: previews are drawn by the DM app beside the chat, as the native chat did.
    setSourcePreviewHost({
      show: request => this.host()?.showPreview?.(JSON.stringify(request)),
      hide: immediate => this.host()?.hidePreview?.(immediate),
      showBreakdown: request => this.host()?.showBreakdown?.(JSON.stringify(request)),
      hideBreakdown: () => this.host()?.hideBreakdown?.(),
    });
    this.element = el('div', { class: 'dm-chat' }, this.state, this.chat.element);
    this.api = {
      setSecretRoll: secret => this.changeSecretRoll(secret === true, false),
      secretRoll: () => this.secret,
      onSecretRollChanged: callback => { this.secretListeners.push(callback); },
      setVisible: visible => this.chat.setVisible(visible !== false),
      markRead: () => this.chat.markRead(),
      isUnread: () => this.chat.isUnread,
      onUnreadChanged: callback => { this.unreadListeners.push(callback); },
      focusInput: () => this.chat.input.focus(),
      closeBreakdown: () => closeRollBreakdown(),
    };
  }

  start(): void {
    if (!this.token) {
      this.showState('Not hosting. The chat appears when you host an Online Play session.');
      this.setComposerEnabled(false);
      return;
    }
    this.connect();
  }

  stop(): void {
    this.stopped = true;
    if (this.reconnectTimer !== null) clearTimeout(this.reconnectTimer);
    this.socket?.close();
    this.chat.dispose();
  }

  private connect(): void {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const socket = this.createSocket(`${proto}//${location.host}/ws?dm-chat=${encodeURIComponent(this.token)}`);
    this.socket = socket;
    if (!this.chat.log.length) this.showState('Connecting...');
    socket.onopen = () => {
      this.attempts = 0;
      this.showState(null);
      this.setComposerEnabled(true);
    };
    socket.onmessage = event => {
      let message: DmServerMessage;
      try { message = JSON.parse(String(event.data)) as DmServerMessage; } catch { return; }
      timed(`message ${message.type}`, () => this.handle(message));
    };
    socket.onclose = event => {
      if (this.socket !== socket) return;
      this.socket = null;
      this.failPending();
      if (this.stopped) return;
      this.setComposerEnabled(false);
      if (event.code === 1008) {
        this.endSession('The DM chat session has expired. Reopen the chat from the DM app.');
        return;
      }
      this.showState('Connection lost. Reconnecting...');
      this.reconnectTimer = window.setTimeout(() => {
        this.reconnectTimer = null;
        if (!this.stopped) this.connect();
      }, backoffDelay(this.attempts++));
    };
  }

  /** One message from the host's DM-chat socket. */
  handle(message: DmServerMessage): void {
    switch (message.type) {
      case 'dmChatHello':
        document.title = message.sessionName ? `Chat - ${message.sessionName}` : 'Chat';
        break;
      case 'roster':
        this.chat.setRecipients((message.players ?? []).filter(player => player.connections > 0)
          .sort((a, b) => a.playerName.localeCompare(b.playerName))
          .map(player => ({ value: player.playerId, label: player.playerName })));
        break;
      case 'dmHistory':
        this.chat.replace((Array.isArray(message.messages) ? message.messages : []).map(entryOf));
        break;
      case 'chat':
      case 'roll':
        this.chat.add(entryOf(message));
        break;
      case 'chatActions': {
        const entry = this.chat.find(message.id, message.ts);
        if (!entry) break;
        entry.m = { ...entry.m, dmActions: message.players } as typeof entry.m;
        this.chat.render(entry);
        break;
      }
      case 'chatUpdate':
        // A replaced message keeps its Player actions summary until the next `chatActions`.
        this.chat.updateChat(message.message, (previous, next) => ({ ...next, dmActions: next.dmActions ?? previous.dmActions }));
        break;
      case 'rollUpdate':
        this.chat.updateRoll(message);
        break;
      case 'chatDeleted':
        this.chat.remove(message.id, message.ts);
        break;
      case 'chatCleared':
        closeRollBreakdown();
        this.chat.replace([]);
        break;
      case 'cardStock':
        this.chat.refreshCardStock(message.actorId);
        break;
      case 'dmResult':
        this.result(message);
        break;
      case 'dmDamageTargets':
        // The Apply damage window's own socket asks for these; the chat never does.
        break;
      case 'dmDamage': {
        const entry = this.chat.find(message.id, message.ts);
        if (!entry) break;
        entry.m = { ...entry.m, dmDamage: message.applied } as typeof entry.m;
        this.chat.render(entry);
        break;
      }
      case 'dicePresets':
        this.presets.accept(message);
        break;
      case 'kicked':
        this.endSession(message.reason ? `${message.reason}. The chat returns when you host again.` : 'Not hosting. The chat returns when you host again.');
        break;
      case 'error':
        this.chat.showStatus(message.message);
        break;
    }
  }

  private renderCard(entry: LogEntry): HTMLElement {
    // No grab handler and no roll actions: the DM sees stock and "To party", not Grab, and no player buttons; the DM's own
    // offers also show "Cancel offer".
    const card = renderLogEntry(entry, 'dm', undefined, text => this.chat.showStatus(text), undefined,
      (shared, quantity) => this.toParty(shared, quantity),
      async shared => { await cardRequest(`/${encodeURIComponent(shared.cardId)}/cancel`, {}); });
    const remove = iconButton('delete', 'Delete for everyone', () => this.send({ type: 'dmDelete', id: Number(entry.m.id), ts: entry.m.ts }));
    remove.classList.add('message-delete');
    card.querySelector('.message-header')?.append(remove);
    if (entry.kind === 'roll' && isPlayerDamageRoll(entry.m)) {
      const roll = entry.m;
      const chips = appliedDamageChips(roll.dmDamage, item => void this.request({ type: 'dmUndoDamage', id: Number(roll.id), ts: roll.ts, entry: item })
        .then(error => { if (error) this.chat.showStatus(error); }));
      if (chips) card.append(chips);
      card.append(applyDamageButton(!!roll.dmDamage?.length, () => this.openApplyDamage(roll)));
    }
    const footer = playerActionsFooter(entry.m.dmActions);
    if (footer) card.append(footer);
    return card;
  }

  /**
   * Apply damage: the DM app opens the picker in its own window (`dmChatHost.openApplyDamage`), never inside the chat's narrow
   * WebView. A page without the host (opened in a browser for debugging) opens the same page in a browser window.
   */
  private openApplyDamage(roll: RollMessage): void {
    const request = JSON.stringify(applyDamageRequest(roll));
    const host = this.host();
    if (host?.openApplyDamage) host.openApplyDamage(request);
    else window.open(`/?dm-damage=1&roll=${encodeURIComponent(request)}#${this.token}`, '_blank', 'width=600,height=680');
  }

  /** Sends a command and resolves with its `dmResult` error, or undefined when it worked. */
  private request(command: Record<string, unknown>, reqId = randomId()): Promise<string | undefined> {
    if (!this.send({ ...command, reqId })) return Promise.resolve('Not connected.');
    return new Promise(resolve => this.requests.set(reqId, resolve));
  }

  /** Moves units of a transfer offer into the party inventory (silent for the DM: no chat line). */
  private async toParty(card: SharedCard, quantity: number): Promise<void> {
    const result = await cardRequest<{ quantity?: number }>(`/${encodeURIComponent(card.cardId)}/to-party`, { quantity });
    this.chat.showStatus(sharedText('party.put', { quantity: result.quantity ?? quantity, item: card.item.name }));
  }

  private submit(text: string): void {
    const recipient = this.chat.selectedRecipient();
    if (recipient.offline) {
      this.chat.showStatus('That player is offline. Choose a recipient before sending.');
      return;
    }
    const command = dmCommand(text, recipient.toId, this.secret, this.presets.list);
    if ('error' in command) {
      this.chat.showStatus(command.error as string);
      return;
    }
    const reqId = randomId();
    if (!this.send({ ...command, reqId })) return;
    this.pending.set(reqId, text);
  }

  /** The composer's suggestions: the DM's built-in commands and every dice preset. */
  private commands(): CommandSuggestion[] {
    const builtIn = (command: string, note: string, usage: string) => ({ command, note: `${note} · built-in`, usage });
    return [
      builtIn('em', 'Emote', '/em action'), builtIn('r', 'Roll dice', '/r 2d6+3'), builtIn('roll', 'Roll dice', '/roll 2d6+3'),
      builtIn('sr', 'Secret roll', '/sr 1d20'), builtIn('secret', 'Secret roll', '/secret 1d20'),
      builtIn('reaction', 'Reaction roll', '/reaction Agility 12'), builtIn('group', 'Group action', '/group Agility 14'),
      builtIn('gold', 'Offer gold', '/gold 500'),
      ...this.presets.list.map(preset => ({ command: preset.command, note: `${preset.name} · ${preset.ownerName ?? preset.owner}`,
        usage: presetUsage(preset) })),
    ];
  }

  private send(command: Record<string, unknown>): boolean {
    if (!this.socket || this.socket.readyState !== 1) {
      this.chat.showStatus('Not connected. Your message was not sent.');
      return false;
    }
    this.socket.send(JSON.stringify(command));
    return true;
  }

  private result(message: Extract<DmServerMessage, { type: 'dmResult' }>): void {
    const waiting = message.reqId === undefined ? undefined : this.requests.get(String(message.reqId));
    if (waiting) {
      this.requests.delete(String(message.reqId));
      waiting(message.ok ? undefined : message.error ?? 'The command failed.');
      return;
    }
    const text = message.reqId === undefined ? undefined : this.pending.get(String(message.reqId));
    if (message.reqId !== undefined) this.pending.delete(String(message.reqId));
    if (!message.ok) {
      this.chat.showStatus(message.error ?? 'The command failed.');
      return;
    }
    this.chat.showStatus(null);
    if (text !== undefined && this.chat.input.value.trim() === text) this.chat.input.value = '';
  }

  private failPending(): void {
    this.pending.clear();
    for (const waiting of this.requests.values()) waiting('Connection lost.');
    this.requests.clear();
  }

  private changeSecretRoll(secret: boolean, fromPage: boolean): void {
    const changed = this.secret !== secret;
    this.secret = secret;
    this.secretToggle.setAttribute('aria-pressed', String(secret));
    this.secretToggle.classList.toggle('active', secret);
    if (!fromPage || !changed) return;
    this.host()?.secretRollChanged?.(secret);
    for (const listener of this.secretListeners) listener(secret);
  }

  private showState(text: string | null): void {
    this.state.textContent = text ?? '';
    this.state.classList.toggle('hidden', !text);
  }

  private setComposerEnabled(enabled: boolean): void {
    for (const control of [this.chat.input, this.chat.sendButton, this.chat.recipient]) control.disabled = !enabled;
  }

  /** Hosting stopped or the grant expired: clear the log and stop; the host reloads the page with a new grant. */
  private endSession(text: string): void {
    this.stopped = true;
    if (this.reconnectTimer !== null) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    const socket = this.socket;
    this.socket = null;
    socket?.close();
    this.chat.replace([]);
    this.chat.recipient.value = '';
    this.chat.setRecipients([]);
    this.chat.setUnread(false);
    this.chat.showStatus(null);
    this.setComposerEnabled(false);
    this.showState(text);
  }
}

/** Entry for `/?dm-chat=1#<token>`: reads and strips the token, connects, and exposes `window.dmChat` for the host. */
export function startDmChat(root: HTMLElement): DmChatPage {
  const token = location.hash.slice(1);
  history.replaceState(null, '', location.pathname + location.search);
  // Shared-card stock (`GET /api/chat-cards/{id}`) goes through hostFetch with the same bearer and no cookies.
  startSession({ dmSheetToken: token });
  document.title = 'Chat';
  const page = new DmChatPage(token, url => new WebSocket(url) as unknown as SocketLike,
    () => (window as unknown as { dmChatHost?: DmChatHostBridge }).dmChatHost);
  root.replaceChildren(page.element);
  (window as unknown as { dmChat: DmChatApi }).dmChat = page.api;
  // This code is loaded on demand, often after the window's load event: tell the DM app the bridge is there.
  window.dispatchEvent(new Event(DM_CHAT_READY_EVENT));
  window.addEventListener('pagehide', () => page.stop(), { once: true });
  // The chat cards read the shared texts, loaded once before the chat connects.
  // A failed load is retried with the connection's backoff; the chat connects once it succeeds.
  void retryTexts(() => installHostTexts(path => hostFetch(path)), error => console.warn(`${error.message} Retrying...`), backoffDelay)
    .then(() => page.start(), (error: Error) => { root.replaceChildren(el('p', { class: 'error', role: 'alert' }, error.message)); });
  return page;
}
