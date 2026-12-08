import type { AudioMessage } from '../../audio';
import type { HandoutFile } from '../../protocol';
import { ignoreMessage, type MessageHandlerGroup, type MessageOf } from '../message-router';
import type { SidebarSection } from '../sidebar';

/** What the session messages need from the App shell. */
export interface SessionHandlersHost {
  playerId: string;
  connectedPlayers: Set<string>;
  playerColors: Map<string, string>;
  readonly view: { playerId: string; campaignId: string };
  readonly chat: {
    resetActionReports(): void;
    updateRecipients(players: Array<{ playerId: string; playerName: string }>): void;
  };
  readonly compendium: { revalidate(): Promise<void> };
  readonly sheets: { refreshInventoryRarities(): void; refreshAll(): void };
  readonly tools: { setAccountColor(campaignId: string, playerId: string, color?: string): void; enable(): void };
  readonly notes: { setSession(campaign: string, player: string): void; open(): Promise<void> };
  readonly handouts: { update(folders: string[], files: HandoutFile[]): void; open(id: string, name: string): void; closeAll(): void;
    setSession(campaign: string, player: string): void };
  readonly sidebar: { readonly section: SidebarSection | null; showFiles(): void };
  readonly overlays: { renderRoster(msg: MessageOf<'roster'>): void };
  readonly settingsPanel: { setAudioAvailable(available: boolean): void };
  readonly audio: { apply(msg: AudioMessage): Promise<void> };
  /** The physical dice tray: on or off for the table, and this page's readiness for the (new) connection. */
  readonly tray: { connected(physicalDice: boolean): void };
  toast(text: string): void;
  setPaused(paused: boolean): void;
  /** Stops the page and shows why. */
  endSession(text: string): void;
}

/** The login (`hello`), the roster, audio, handouts, and the end of the session. */
export function sessionHandlers(app: SessionHandlersHost) {
  return {
    // Sent on every (re)connection: the page starts over for the player and campaign it names.
    hello: msg => {
      const campaignId = msg.campaignId ?? '';
      app.chat.resetActionReports();
      void app.compendium.revalidate().catch((error: Error) => app.toast(error.message));
      app.sheets.refreshInventoryRarities();
      app.playerId = msg.playerId;
      app.tools.setAccountColor(campaignId, msg.playerId, msg.accountColor);
      app.notes.setSession(campaignId, msg.playerId);
      if (app.sidebar.section === 'notes') void app.notes.open();
      app.handouts.setSession(campaignId, msg.playerId);
      app.handouts.closeAll();
      app.sidebar.showFiles();
      app.sheets.refreshAll();
      app.view.playerId = msg.playerId;
      app.view.campaignId = campaignId;
      app.tools.enable();
      app.setPaused(msg.paused);
      app.tray.connected(msg.physicalDice === true);
    },
    roster: msg => {
      app.connectedPlayers = new Set(msg.players.filter(p => p.connections > 0).map(p => p.playerId));
      app.playerColors = new Map(msg.players.flatMap(p => p.color ? [[p.playerId, p.color] as const] : []));
      app.chat.updateRecipients(msg.players);
      app.overlays.renderRoster(msg);
    },
    audio: msg => {
      app.settingsPanel.setAudioAvailable(msg.enabled);
      void app.audio.apply(msg);
    },
    handouts: msg => app.handouts.update(msg.folders, msg.files),
    handoutShow: msg => app.handouts.open(msg.id, msg.name),
    kicked: msg => app.endSession(`You were removed from the session${msg.reason ? ': ' + msg.reason : '.'}`),
    error: msg => app.toast(msg.message),
    // The connection answers these itself; they never reach the page.
    clockSync: ignoreMessage,
    ping: ignoreMessage,
  } satisfies MessageHandlerGroup;
}
