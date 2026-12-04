import type { GameState, Measurement, Token } from '../../protocol';
import type { Store } from '../../store';
import type { DrawingHistory } from '../drawing-history';
import type { MessageHandlerGroup } from '../message-router';
import type { TokenMoves } from '../token-moves';

/** What the map messages need from the App shell. */
export interface MapHandlersHost {
  readonly store: Store;
  readonly view: {
    setState(state: GameState | null): void;
    setMeasurements(items: Measurement[]): void;
    tokenMoved(token: Token, x: number, y: number): void;
  };
  readonly conn: { send(message: Record<string, unknown>): boolean };
  readonly moves: Pick<TokenMoves, 'clear' | 'syncInFlight' | 'acknowledge' | 'reject'>;
  readonly drawings: Pick<DrawingHistory, 'acknowledge' | 'reject'>;
  readonly chat: { replace(tail: NonNullable<GameState['chatTail']>): void };
  toast(text: string): void;
  setPaused(paused: boolean): void;
  /** Updates the page after the state changed; `full` after a snapshot. */
  afterState(full: boolean): void;
  /** Inside a batch of state messages, keeps this delta's changed paths for the batch's one update. */
  collectBatchedChanges(): void;
}

/** The game state (snapshots and deltas), token moves, measurements, command results and the pause. */
export function mapHandlers(app: MapHandlersHost) {
  return {
    snapshot: msg => {
      app.store.applySnapshot(msg.seq, msg.state);
      app.moves.clear();
      app.moves.syncInFlight();
      app.afterState(true);
      if (app.store.state?.chatTail) app.chat.replace(app.store.state.chatTail);
    },
    delta: msg => {
      const result = app.store.applyDelta(msg.seq, msg.ops);
      if (result === 'gap') app.conn.send({ type: 'resync', lastSeq: app.store.lastSeq });
      else if (result === 'ok') {
        app.collectBatchedChanges();
        app.moves.syncInFlight();
        app.afterState(false);
      }
    },
    // Another connection's accepted move; a token this page moved itself keeps its local position.
    tokenMoved: msg => {
      const s = app.store.state;
      const token = s && msg.mapKey === `${s.mapId}/${s.levelId}` ? s.tokens.find((t) => t.id === msg.id) : undefined;
      if (token && !app.store.hasLocalMove(token.id)) app.view.tokenMoved(token, msg.x, msg.y);
    },
    measurements: msg => {
      if (msg.mapKey === `${app.store.state?.mapId}/${app.store.state?.levelId}`) app.view.setMeasurements(msg.items);
    },
    ack: msg => {
      app.drawings.acknowledge(msg.cmdId);
      if (app.moves.acknowledge(msg.cmdId, msg.seq)) app.view.setState(app.store.state);
    },
    reject: msg => {
      app.drawings.reject(msg.cmdId);
      app.moves.reject(msg.cmdId, msg.token);
      // A door that is locked, or cannot be used while paused or after a map change, is no edit of the player's.
      if (msg.cmdId.startsWith('portal-') && (msg.reason === 'locked' || msg.reason === 'paused'
        || msg.reason === 'Map changed or game paused')) return;
      app.toast(msg.reason === 'paused' ? 'The game is paused.' : `Edit rejected: ${msg.reason}`);
    },
    pause: msg => app.setPaused(msg.paused),
  } satisfies MessageHandlerGroup;
}
