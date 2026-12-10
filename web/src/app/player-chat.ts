import { cardRequest } from '../api';
import { pickActor } from '../actor-picker';
import { LogEntry, renderLogEntry } from '../chat';
import { setItemLinkClaimer, type ItemLinkMessage } from '../item-links';
import { claimItemLink } from '../item-links-api';
import { ChatActionReports } from '../chat-action-reports';
import { chatEntryShown, type ChatViewer } from '../chat-filter';
import { emoteCommand } from '../chat-command';
import { presetCommand, presetUsage } from '../dice-presets/model';
import { type DicePresetStore } from '../dice-presets/store';
import type { CommandSuggestion } from '../dice-presets/suggestions';
import { ChatPanel, MAX_CHAT_ENTRIES, renderChatLog } from '../chat-panel';
import { rollButtons } from '../daggerheart/rollbuttons';
import { sharedText } from '../daggerheart/text-catalog';
import type { Actor, ChatMessage, GameState, RollMessage } from '../protocol';
import { INVENTORY_DRAG, pickOfferQuantity, postCard, postPartyCard, waitForInventoryDrag, type InventoryDrop, type GrabQuantity, type SharedCard, type SharedEntry } from '../shared-cards';
import type { Store } from '../store';
import type { SheetHandle } from './sheet-host';

/** What the player chat needs from the App shell. */
export interface PlayerChatHost {
  readonly playerId: string;
  readonly store: Store;
  readonly conn: {
    readonly isOpen: boolean;
    readonly sessionId: string;
    readonly chatActionReports: boolean;
    send(message: Record<string, unknown>): boolean;
  };
  readonly sheets: {
    readonly handles: ReadonlyMap<string, SheetHandle>;
    ensureSheet(actor: Actor): Promise<SheetHandle>;
  };
  readonly actors: { readonly mine: readonly Actor[]; active(): Actor | undefined; enabled(): Actor[] };
  /** The campaign's dice presets: typed as commands in the composer. */
  readonly presets: DicePresetStore;
  toast(text: string): void;
  /** Whether the Chat section is the open sidebar section. */
  chatVisible(): boolean;
  /** Opens the Chat section, after a card was posted. */
  showChat(): void;
  /** Marks the Chat section button while there are unread messages. */
  setUnread(unread: boolean): void;
}

/**
 * The player's chat: the log with roll and action buttons for the player's sheets, the composer (messages, `/em` emotes
 * and `/roll`), and the shared cards. Inventory entries dropped on the chat are offered for transfer
 * (asking how many, like the transfer button); a card's items can be
 * grabbed into another owned character.
 */
export class PlayerChat {
  readonly panel: ChatPanel;
  private submitting = false;
  private actionReports?: ChatActionReports;
  private rollActionsPending = false;

  constructor(private readonly host: PlayerChatHost) {
    this.panel = new ChatPanel({
      renderCard: e => this.renderEntry(e),
      submit: text => this.submit(text),
      placeholder: 'Message, /em action, /roll 2d6+3 or a dice preset like /coin',
      fixedRecipients: [{ value: '', label: 'Everyone' }, { value: 'dm', label: 'Gamemaster' }],
      onUnreadChanged: unread => host.setUnread(unread),
      commands: () => this.commands(),
    });
    setItemLinkClaimer((message, index, name) => { void this.claimItem(message, index, name).catch((error: Error) => host.toast(error.message)); });
    this.listenForDrops();
  }

  /** Rolls a dice preset with its default arguments (the Settings window's Dice roll presets Roll), to the chosen recipient. */
  rollPreset(command: string): void {
    const recipient = this.panel.recipient;
    if (recipient.selectedOptions[0]?.disabled) {
      this.host.toast('That player is offline. Choose a recipient before sending.');
      return;
    }
    const toId = recipient.value || undefined;
    if (!this.host.conn.send({ type: 'roll', preset: command, args: [], toId, whisper: toId === 'dm' }))
      this.host.toast('Not connected. Your roll was not sent.');
  }

  /** The composer's suggestions: the player's built-in commands and every dice preset. */
  private commands(): CommandSuggestion[] {
    return [
      { command: 'em', note: 'Emote · built-in', usage: '/em action' },
      { command: 'roll', note: 'Roll dice · built-in', usage: '/roll 2d6+3' },
      { command: 'r', note: 'Roll dice · built-in', usage: '/r 2d6+3' },
      ...this.host.presets.list.map(preset => ({ command: preset.command,
        note: `${preset.name} · ${preset.owner === this.host.playerId ? 'you' : preset.ownerName ?? ''}`, usage: presetUsage(preset) })),
    ];
  }

  /** Claims an item link of a preset roll or report into one of the player's characters (asked when they have several). */
  private async claimItem(message: ItemLinkMessage, index: number, name: string): Promise<void> {
    const actors = this.host.actors.mine.filter(a => !a.disabled);
    if (!actors.length) throw new Error(`You need a character to receive ${name}.`);
    const picked = await pickActor(actors, `Claim ${name}`, 'Claim');
    const actor = picked ? actors.find(a => a.id === picked.id) : null;
    if (!actor) return;
    const handle = await this.host.sheets.ensureSheet(actor);
    await handle.save.flush();
    await claimItemLink(message, index, actor.id);
    await handle.save.refresh();
    handle.bus.notify();
    this.host.toast(`${name} added to ${actor.name}.`);
  }

  get element(): HTMLElement { return this.panel.element; }
  get log(): LogEntry[] { return this.panel.log; }
  set log(log: LogEntry[]) { this.panel.log = log; }

  /**
   * Re-renders the log; `updatedEntry` gets a new card, the other entries keep theirs. Entries the player's chat filter
   * hides keep their cards (hidden), so changing the filter brings them back with their buttons.
   */
  render(updatedEntry?: LogEntry): void {
    this.actionReports ??= new ChatActionReports(this.panel.logContent,
      report => this.host.conn.chatActionReports && this.host.conn.send(report));
    const viewer = this.viewer();
    renderChatLog(this.panel, this.host.chatVisible(), updatedEntry, e => this.renderEntry(e), e => chatEntryShown(e, viewer));
  }

  add(e: LogEntry): void {
    // A message the chat filter hides does not mark the chat unread.
    if (chatEntryShown(e, this.viewer())) this.panel.noteNewMessage();
    this.log.push(e);
    if (this.log.length > MAX_CHAT_ENTRIES) this.log.shift();
    this.render();
  }

  /** Replaces the log with the chat tail of a snapshot. */
  replace(tail: NonNullable<GameState['chatTail']>): void {
    this.log = tail.map(c => c.type === 'roll' ? { kind: 'roll', m: c as RollMessage } : { kind: 'chat', m: c as ChatMessage });
    this.render();
  }

  /** Forgets the action reports sent on an earlier connection. */
  resetActionReports(): void {
    this.actionReports?.reset();
  }

  /** Repaints the roll and action buttons of every card once, after the sheets, actors or Fear changed. */
  scheduleRollActions(): void {
    if (this.rollActionsPending) return;
    this.rollActionsPending = true;
    queueMicrotask(() => {
      this.rollActionsPending = false;
      this.panel.logContent.querySelectorAll('.roll-actions').forEach(box => box.dispatchEvent(new Event('refresh-roll-actions')));
    });
  }

  /** Lists the other players as recipients, by name. */
  updateRecipients(players: Array<{ playerId: string; playerName: string }>): void {
    this.panel.setRecipients(players.filter(p => p.playerId !== this.host.playerId)
      .sort((a, b) => a.playerName.localeCompare(b.playerName))
      .map(p => ({ value: p.playerId, label: p.playerName })));
  }

  refreshCardStock(actorId?: string): void {
    this.panel.refreshCardStock(actorId || undefined);
  }

  /** Posts a sheet entry as a card to the chosen recipient, after saving the sheet. */
  async shareEntry(actorId: string, entry: SharedEntry, offerQuantity?: number): Promise<void> {
    const toId = this.cardRecipient();
    const handle = this.host.sheets.handles.get(actorId);
    if (handle) await handle.save.flush();
    await postCard(actorId, entry, toId, offerQuantity);
    this.host.showChat();
  }

  /** Posts a party inventory entry as a card to the chosen recipient. */
  async sharePartyEntry(entry: SharedEntry): Promise<void> {
    await postPartyCard(entry, this.cardRecipient());
    this.host.showChat();
  }

  /** The chosen recipient of a card (undefined for everyone); throws when the card cannot be posted now. */
  private cardRecipient(): string | undefined {
    if (!this.host.conn.isOpen) throw new Error('Not connected. Your card was not posted.');
    const recipient = this.panel.recipient;
    if (recipient.selectedOptions[0]?.disabled) throw new Error('That player is offline. Choose a recipient before sharing.');
    return recipient.value || undefined;
  }

  dispose(): void {
    this.panel.dispose();
  }

  /** The player and their characters, for the chat filter's "mine". */
  private viewer(): ChatViewer {
    const mine = this.host.actors.mine;
    return { playerId: this.host.playerId, actorIds: new Set(mine.map(a => a.id)), actorNames: new Set(mine.map(a => a.name)) };
  }

  private renderEntry(e: LogEntry): HTMLElement {
    return renderLogEntry(e, this.host.playerId, (card, quantity) => this.grabCard(card, quantity),
      (message) => this.host.toast(message), (m) => this.rollActions(m), (card, quantity) => this.cardToParty(card, quantity),
      card => this.cancelOffer(card));
  }

  /** Cancels the player's own transfer offer: no more grabs or moves to the party; what was taken stays taken. */
  private async cancelOffer(card: SharedCard): Promise<void> {
    try {
      await cardRequest(`/${encodeURIComponent(card.cardId)}/cancel`, {});
    } finally {
      this.refreshCardStock(card.actorId);
    }
  }

  /** Moves units of a transfer offer into the party inventory; an offer of one of the player's sheets is saved first and reloaded after. */
  private async cardToParty(card: SharedCard, quantity: number): Promise<void> {
    const own = this.host.actors.mine.some(a => a.id === card.actorId) ? this.host.sheets.handles.get(card.actorId) : undefined;
    if (own) await own.save.flush();
    try {
      const result = await cardRequest<{ quantity?: number }>(`/${encodeURIComponent(card.cardId)}/to-party`, { quantity });
      if (own) {
        await own.save.refresh();
        own.bus.notify();
      }
      this.host.toast(sharedText('party.put', { quantity: result.quantity ?? quantity, item: card.item.name }));
    } finally {
      this.refreshCardStock(card.actorId);
    }
  }

  private async submit(text: string): Promise<void> {
    const { conn, actors, sheets } = this.host;
    const input = this.panel.input;
    const recipient = this.panel.recipient;
    if (this.submitting) return;
    if (recipient.selectedOptions[0]?.disabled) {
      this.host.toast('That player is offline. Choose a recipient before sending.');
      return;
    }
    const toId = recipient.value || undefined;
    const whisper = toId === 'dm';
    const identity = actors.active();
    const emote = emoteCommand(text, [...actors.mine]);
    if (emote && 'error' in emote) {
      this.host.toast(emote.error);
      return;
    }
    // A renamed character speaks under its new name only once the sheet is saved.
    const handle = identity && sheets.handles.get(identity.id);
    if (handle && handle.character.name !== identity.name) {
      this.submitting = true;
      try {
        await handle.save.flush();
      } catch {
        return;
      } finally {
        this.submitting = false;
      }
    }
    const roll = /^\/(?:roll|r)\s+(.+)$/i.exec(text);
    // A dice preset (`/forage "dark swamp" 2`): the host resolves it and throws its dice.
    const preset = presetCommand(text, this.host.presets.list);
    if (preset && 'error' in preset) {
      this.host.toast(preset.error);
      return;
    }
    const sent = preset ? conn.send({ type: 'roll', ...preset, toId, whisper })
      : roll ? conn.send({ type: 'roll', expression: roll[1], toId, whisper })
      : conn.send({ type: 'chat', ...(emote ?? { text }), toId, whisper });
    if (sent && input.value.trim() === text) input.value = '';
    else this.host.toast('Not connected. Your message was not sent.');
  }

  private listenForDrops(): void {
    const section = this.panel.element;
    section.addEventListener('dragover', (e) => {
      if (!e.dataTransfer?.types.includes(INVENTORY_DRAG)) return;
      e.preventDefault();
      e.dataTransfer.dropEffect = 'copy';
      section.classList.add('inventory-drop-target');
    });
    section.addEventListener('dragleave', (e) => {
      if (!(e.relatedTarget instanceof Node) || !section.contains(e.relatedTarget)) section.classList.remove('inventory-drop-target');
    });
    section.addEventListener('drop', (e) => {
      section.classList.remove('inventory-drop-target');
      if (!e.dataTransfer?.types.includes(INVENTORY_DRAG)) return;
      e.preventDefault();
      const drop = async () => {
        const payload = JSON.parse(e.dataTransfer!.getData(INVENTORY_DRAG)) as InventoryDrop;
        await waitForInventoryDrag(payload.token);
        // Like the transfer button: offer all units of the entry, asking how many when there is more than one.
        const quantity = await pickOfferQuantity(payload.entry, payload.available ?? 1);
        if (quantity !== null) await this.shareEntry(payload.actorId, payload.entry, quantity);
      };
      void drop().catch((e: Error) => this.host.toast(e.message));
    });
  }

  private async grabCard(card: SharedCard, quantity: GrabQuantity): Promise<void> {
    const actors = this.host.actors.mine.filter(a => !a.disabled && a.id !== card.actorId);
    if (!actors.length) throw new Error(`You need a different owned character to receive this ${card.category === 'gold' ? 'gold' : 'item'}.`);
    const picked = await pickActor(actors, `Receive ${card.item.name}`, quantity === 'all' ? 'Grab all' : 'Grab');
    const actor = picked ? actors.find(a => a.id === picked.id) : null;
    if (!actor) return;
    const handle = await this.host.sheets.ensureSheet(actor);
    await handle.save.flush();
    try {
      await cardRequest(`/${encodeURIComponent(card.cardId)}/grab`,
        quantity === 'all' ? { actorId: actor.id, all: true } : { actorId: actor.id, all: false, quantity });
      await handle.save.refresh();
      handle.bus.notify();
      this.host.toast(`${card.item.name} transferred to ${actor.name}.`);
    } finally {
      this.refreshCardStock(card.actorId);
    }
  }

  private rollActions(m: RollMessage | ChatMessage): HTMLElement | null {
    const { store, conn, actors, sheets } = this.host;
    return rollButtons(m, {
      playerId: this.host.playerId,
      sessionId: () => conn.sessionId,
      actorIds: () => actors.enabled().map(a => a.id),
      targetActors: () => (store.state?.actors ?? []).filter(a => !a.disabled),
      isActorActive: id => store.state?.actors.find(a => a.id === id)?.disabled !== true,
      sheet: async (id) => {
        const actor = actors.mine.find(a => a.id === id && !a.disabled);
        if (!actor) return undefined;
        await sheets.ensureSheet(actor);
        return sheets.handles.get(id);
      },
      send: (roll) => conn.send({ type: 'roll', ...roll }),
      log: (text, rollSource) => { conn.send({ type: 'chat', text, rollSource, whisper: false }); },
      toast: (message) => this.host.toast(message),
      takeDamage: async (damage, type, direct) => {
        const actor = actors.active();
        if (!actor) return sharedText('rollButtons.takeDamage.noCharacter');
        const handle = await sheets.ensureSheet(actor);
        return handle.bus.takeDamage?.({ damage, type, ...direct && { direct: true } }) ? undefined : sharedText('rollButtons.takeDamage.notReady');
      },
    });
  }
}
