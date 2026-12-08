import type { DiceThrow } from '../../dice3d/types';
import type { MessageHandlerGroup } from '../message-router';

/** What the physical dice messages need from the App shell. */
export interface DiceHandlersHost {
  readonly tray: { addThrow(t: DiceThrow): void; setTable(enabled: boolean): void; setStream(on: boolean): void };
  readonly physicalRoller: { answered(requestId: string, values: unknown): void };
}

/** Physical dice: throws for the shared tray, the DM's table switch and streaming the tray to the DM app (`dice3d/tray.ts`). */
export function diceHandlers(app: DiceHandlersHost) {
  return {
    diceThrow: ({ type: _type, ...t }) => app.tray.addThrow(t),
    diceTable: msg => app.tray.setTable(msg.enabled),
    diceStream: msg => app.tray.setStream(msg.on),
    throwResult: msg => app.physicalRoller.answered(msg.requestId, msg.values),
  } satisfies MessageHandlerGroup;
}
