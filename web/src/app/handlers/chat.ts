import type { LogEntry } from '../../chat';
import type { RollUpdate } from '../../daggerheart/sheet/sheet-bus';
import type { RollMessage } from '../../protocol';
import type { Store } from '../../store';
import type { MessageHandlerGroup } from '../message-router';

/** What the chat messages need from the App shell. */
export interface ChatHandlersHost {
  readonly store: Pick<Store, 'state' | 'applyRollUpdate'>;
  readonly chat: {
    log: LogEntry[];
    add(entry: LogEntry): void;
    render(updatedEntry?: LogEntry): void;
    refreshCardStock(actorId?: string): void;
  };
  readonly sheets: { deliverRoll(m: RollMessage): void; deliverRollUpdate(m: RollUpdate): void };
  /** The physical dice tray: a roll of a throw ends the throw (its dice still roll out when the host rolled without them). */
  readonly tray: { rollArrived(throwId: string): void };
  /** The campaign's dice presets (`dicePresets`). */
  readonly presets: { accept(list: import('../../dice-presets/model').DicePresetList): void };
}

/**
 * Chat messages and rolls. An updated message keeps its place in the log (and its card's open disclosures); the chat tail
 * of the state follows, so a later snapshot does not bring back the old text. Every roll also goes to the player's sheets.
 */
export function chatHandlers(app: ChatHandlersHost) {
  return {
    chat: msg => app.chat.add({ kind: 'chat', m: msg }),
    chatUpdate: msg => {
      const entry = app.chat.log.find(e => e.kind === 'chat' && e.m.id === msg.message.id && e.m.ts === msg.message.ts);
      if (entry) entry.m = msg.message;
      const tail = app.store.state?.chatTail;
      if (tail) {
        const index = tail.findIndex(m => m.id === msg.message.id && m.ts === msg.message.ts);
        if (index >= 0) tail[index] = { type: 'chat', ...msg.message };
      }
      app.chat.render(entry);
    },
    chatDeleted: msg => {
      app.chat.log = app.chat.log.filter(entry => entry.m.id !== msg.id || entry.m.ts !== msg.ts);
      const state = app.store.state;
      if (state?.chatTail) state.chatTail = state.chatTail.filter(entry => entry.id !== msg.id || entry.ts !== msg.ts);
      app.chat.render();
    },
    chatCleared: _msg => {
      app.chat.log = [];
      const state = app.store.state;
      if (state?.chatTail) state.chatTail = [];
      app.chat.render();
    },
    roll: msg => {
      app.chat.add({ kind: 'roll', m: msg });
      if (msg.throwId) app.tray.rollArrived(msg.throwId);
      app.sheets.deliverRoll(msg);
    },
    rollUpdate: msg => {
      app.store.applyRollUpdate(msg);
      const entry = app.chat.log.find(e => e.kind === 'roll' && e.m.id === msg.id && e.m.ts === msg.ts);
      if (entry?.kind === 'roll') {
        const { type: _type, ...update } = msg;
        entry.m = { ...entry.m, ...update };
        app.chat.render(entry);
      }
      app.sheets.deliverRollUpdate(msg);
    },
    cardStock: msg => app.chat.refreshCardStock(msg.actorId),
    dicePresets: msg => app.presets.accept(msg),
  } satisfies MessageHandlerGroup;
}
