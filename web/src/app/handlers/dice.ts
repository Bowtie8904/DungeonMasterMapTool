import type { MessageHandlerGroup } from '../message-router';

/** Physical dice: throws for the shared tray and the DM's table switch. Wired to the tray in `dice3d/tray.ts`. */
export function diceHandlers(_app: unknown) {
  return {
    diceThrow: () => { /* tray wiring pending */ },
    diceTable: () => { /* tray wiring pending */ },
  } satisfies MessageHandlerGroup;
}
