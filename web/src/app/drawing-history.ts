import type { Overlay } from '../protocol';
import type { Store } from '../store';

export type DrawingEdit = { action: 'create' | 'update' | 'delete'; id: string; shape?: Overlay };

interface PendingDrawing {
  /** The edit that undoes this one (for an undo: the undone edit, put back on a rejection). */
  inverse: DrawingEdit;
  undo: boolean;
  /** The shape after this edit; none for a deletion. */
  after?: Overlay;
  /** Whether the acknowledgement records the inverse; cleared when an earlier edit of the same drawing was rejected. */
  record: boolean;
}

/** What drawing edits need from the App shell. */
export interface DrawingHistoryHost {
  readonly store: Store;
  readonly view: { readonly paused: boolean };
  readonly conn: { send(message: Record<string, unknown>): boolean };
  toast(text: string): void;
  /** The next number of the page's command ids. */
  nextCommandNumber(): number;
}

/**
 * The player's drawing edits and their undo history. Each edit is sent as a `drawing` command; its inverse joins the
 * history (at most 100 edits) once the host acknowledged it. The history belongs to one map level.
 */
export class DrawingHistory {
  private history: DrawingEdit[] = [];
  private readonly pending = new Map<string, PendingDrawing>();
  private mapKey = '';

  constructor(private readonly host: DrawingHistoryHost) {}

  send(edit: DrawingEdit, undo = false): void {
    const { store, view, conn } = this.host;
    const state = store.state;
    if (!state || view.paused) return;
    const before = this.pendingShape(edit.id, state.overlays?.find(o => o.id === edit.id));
    const inverse: DrawingEdit = edit.action === 'create' ? { action: 'delete', id: edit.id }
      : { action: edit.action === 'delete' ? 'create' : 'update', id: edit.id,
        shape: before ? { ...before, points: [...before.points] } : undefined };
    if (edit.action !== 'create' && !before) { this.host.toast('Drawing no longer exists.'); return; }
    const cmdId = `tool-${this.host.nextCommandNumber()}`;
    if (conn.send({ type: 'command', kind: 'drawing', ...edit, cmdId, mapId: state.mapId, levelId: state.levelId })) {
      this.pending.set(cmdId, { inverse: undo ? edit : inverse, undo,
        after: edit.action === 'delete' ? undefined : edit.shape, record: true });
    } else {
      if (undo) this.history.push(edit);
      this.host.toast('Not connected. Your edit was not sent.');
    }
  }

  undo(): void {
    if (this.host.view.paused) { this.host.toast('The game is paused.'); return; }
    if (this.pending.size) { this.host.toast('Waiting for the host to confirm your drawing edits.'); return; }
    const edit = this.history.pop();
    if (edit) this.send(edit, true);
  }

  /**
   * The shape of a drawing after this player's latest unconfirmed edit of it: `fallback` (the shape in the state) when
   * there is none, undefined when that edit deleted it.
   */
  pendingShape(id: string, fallback?: Overlay): Overlay | undefined {
    const previous = [...this.pending.values()].reverse().find(p => p.inverse.id === id);
    return previous ? previous.after : fallback;
  }

  acknowledge(cmdId: string): void {
    const edit = this.pending.get(cmdId);
    if (edit && !edit.undo && edit.record) {
      this.history.push(edit.inverse);
      if (this.history.length > 100) this.history.shift();
    }
    this.pending.delete(cmdId);
  }

  reject(cmdId: string): void {
    const drawing = this.pending.get(cmdId);
    if (drawing?.undo) this.history.push(drawing.inverse);
    if (drawing && !drawing.undo) {
      // Later edits may have used this unconfirmed edit as their inverse.
      for (const p of this.pending.values()) {
        if (p.inverse.id === drawing.inverse.id) p.record = false;
      }
    }
    this.pending.delete(cmdId);
  }

  /** Resets the history when the connection drops with edits the host has not confirmed. */
  connectionLost(): void {
    if (!this.pending.size) return;
    this.pending.clear();
    this.history = [];
    this.host.toast('Connection lost before confirmation. Drawing undo history was reset.');
  }

  /** Starts an empty history when the shown map level changes. */
  showMap(mapKey: string): void {
    if (mapKey === this.mapKey) return;
    this.mapKey = mapKey;
    this.history = [];
    this.pending.clear();
  }
}
