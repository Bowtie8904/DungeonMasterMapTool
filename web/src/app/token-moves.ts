import type { MoveCommit } from '../map/map-view';
import type { Store } from '../store';

/** What token moves need from the App shell. */
export interface TokenMovesHost {
  readonly store: Store;
  readonly view: {
    setMovesInFlight(count: number): void;
    corrected(tokenId: string, x: number, y: number): void;
    invalidateVision(): void;
  };
  readonly conn: { send(message: Record<string, unknown>): boolean };
  readonly playerId: string;
  /** The next number of the page's command ids. */
  nextCommandNumber(): number;
}

/**
 * The player's own token moves: each release is sent as a `moveToken` command and shown at once; the store keeps the
 * local position until the host's state catches up, and a rejection or failed send restores the host's position.
 */
export class TokenMoves {
  private readonly pending = new Map<string, MoveCommit>();

  constructor(private readonly host: TokenMovesHost) {}

  commit(m: MoveCommit): void {
    const { store, conn } = this.host;
    const state = store.state;
    if (!state) return;
    const cmdId = `${Date.now().toString(36)}-${this.host.nextCommandNumber()}`;
    this.pending.set(cmdId, m);
    store.beginMove(cmdId, m, this.host.playerId);
    this.syncInFlight();
    if (!conn.send({ type: 'command', cmdId, kind: 'moveToken', tokenId: m.tokenId, x: m.x, y: m.y,
      mapKey: `${state.mapId}/${state.levelId}` })) {
      store.cancelMove(cmdId, m.tokenId, { x: m.prevX, y: m.prevY });
      this.restore(m.tokenId, m.prevX, m.prevY);
      this.pending.delete(cmdId);
      this.syncInFlight();
    }
  }

  /** Forgets the unconfirmed moves, after a snapshot replaced the whole state. */
  clear(): void {
    this.pending.clear();
  }

  /** Whether the command was a move of this page; the store then holds its position until the state at `seq`. */
  acknowledge(cmdId: string, seq?: number): boolean {
    if (!this.pending.delete(cmdId)) return false;
    this.host.store.acknowledgeMove(cmdId, seq);
    this.syncInFlight();
    return true;
  }

  /** Restores the position the host reports for a rejected move (or the position before it), unless a newer move superseded it. */
  reject(cmdId: string, token?: { id: string; x: number; y: number }): void {
    const pending = this.pending.get(cmdId);
    this.pending.delete(cmdId);
    const correction = token ?? (pending ? { id: pending.tokenId, x: pending.prevX, y: pending.prevY } : undefined);
    const applyCorrection = !!pending && !!correction && this.host.store.cancelMove(cmdId, pending.tokenId, correction);
    this.syncInFlight();
    if (correction && applyCorrection) this.restore(correction.id, correction.x, correction.y);
  }

  /** Vision from unconfirmed positions is only tentative and must not become explored fog memory. */
  syncInFlight(): void {
    this.host.view.setMovesInFlight(this.pending.size + this.host.store.movesAwaitingState);
  }

  private restore(tokenId: string, x: number, y: number): void {
    const t = this.host.store.state?.tokens.find((k) => k.id === tokenId);
    if (t) {
      t.x = x;
      t.y = y;
      this.host.view.corrected(tokenId, x, y);
      this.host.view.invalidateVision();
    }
  }
}
