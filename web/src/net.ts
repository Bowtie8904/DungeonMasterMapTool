import { ClockSync } from './clock';
import { ServerMessage } from './protocol';
import { dmSheetAuthorization } from './api';
import { invalidateCompendium } from './daggerheart/compendium';

export interface ConnectionEvents {
  onMessage(msg: ServerMessage): void;
  onMessages?(messages: ServerMessage[]): void;
  /** Called when a socket opened and we must (re)send resync info. */
  onOpen(): void;
  onStatus(status: 'connecting' | 'open' | 'closed' | 'kicked' | 'unauthorized'): void;
}

export function backoffDelay(attempt: number): number {
  return Math.min(15000, 500 * 2 ** Math.min(attempt, 6));
}

/** Auto-reconnecting WebSocket with clock sync. */
export class Connection {
  chatActionReports = false;
  sessionId = '';
  readonly clock = new ClockSync();
  private ws: WebSocket | null = null;
  private attempts = 0;
  private stopped = false;
  private everOpened = false;
  private timers: number[] = [];
  private syncId = 0;
  private reconnectTimer: number | null = null;
  private stateBatch: ServerMessage[] = [];
  private stateBatchFrame: number | null = null;
  private stateBatchTimer: number | null = null;

  constructor(private events: ConnectionEvents, private getLastSeq: () => number) {}

  start(): void {
    this.stopped = false;
    this.open();
  }

  stop(): void {
    this.stopped = true;
    this.flushStateBatch();
    this.clearTimers();
    if (this.reconnectTimer !== null) clearTimeout(this.reconnectTimer);
    this.ws?.close();
  }

  get isOpen(): boolean {
    return this.ws?.readyState === WebSocket.OPEN;
  }

  send(obj: Record<string, unknown>): boolean {
    if (!this.isOpen) return false;
    this.ws!.send(JSON.stringify(obj));
    return true;
  }

  private url(): string {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const params = new URLSearchParams({ 'sheet-sync': '1' });
    const dm = dmSheetAuthorization();
    if (dm) params.set('dm-sheet', dm);
    return `${proto}//${location.host}/ws?${params}`;
  }

  private open(): void {
    this.chatActionReports = false;
    this.events.onStatus('connecting');
    const ws = new WebSocket(this.url());
    this.ws = ws;
    let opened = false;
    ws.onopen = () => {
      opened = true;
      this.everOpened = true;
      this.attempts = 0;
      this.events.onStatus('open');
      this.startClockSync();
      this.events.onOpen();
      const seq = this.getLastSeq();
      if (seq > 0) this.send({ type: 'resync', lastSeq: seq });
    };
    ws.onmessage = (ev) => {
      let msg: ServerMessage;
      try {
        msg = JSON.parse(String(ev.data)) as ServerMessage;
      } catch {
        return;
      }
      if (msg.type === 'clockSync') {
        this.clock.addSample(msg.clientSent, msg.serverTime, performance.now());
        return;
      }
      if (msg.type === 'ping') {
        this.send({ type: 'pong', id: msg.id });
        return;
      }
      if (msg.type === 'snapshot' || msg.type === 'delta' || msg.type === 'tokenMoved') {
        this.queueStateMessage(msg);
        return;
      }
      this.flushStateBatch();
      if (msg.type === 'hello') {
        invalidateCompendium();
        this.chatActionReports = msg.chatActionReports === true;
        this.sessionId = msg.sessionId ?? '';
        if (this.clock.samples === 0) this.clock.seed(msg.serverTime, performance.now());
      }
      if (msg.type === 'catalogChanged') invalidateCompendium();
      if (msg.type === 'kicked') {
        this.stopped = true;
        this.events.onStatus('kicked');
      }
      this.events.onMessage(msg);
    };
    ws.onclose = () => {
      this.flushStateBatch();
      this.clearTimers();
      if (this.stopped) return;
      if (!opened && !this.everOpened) {
        this.events.onStatus('unauthorized');
        this.stopped = true;
        return;
      }
      this.events.onStatus('closed');
      const delay = backoffDelay(this.attempts++);
      this.reconnectTimer = window.setTimeout(() => this.open(), delay);
    };
    ws.onerror = () => {
      /* close follows */
    };
  }

  private sample(): void {
    this.send({ type: 'clockSync', id: ++this.syncId, clientSent: performance.now() });
  }

  private startClockSync(): void {
    this.clearTimers();
    for (let i = 0; i < 8; i++) {
      this.timers.push(window.setTimeout(() => this.sample(), i * 200));
    }
    this.timers.push(window.setInterval(() => this.sample(), 30000));
  }

  private clearTimers(): void {
    for (const t of this.timers) {
      clearTimeout(t);
      clearInterval(t);
    }
    this.timers = [];
    if (this.stateBatchTimer !== null) clearTimeout(this.stateBatchTimer);
    if (this.stateBatchFrame !== null && typeof cancelAnimationFrame === 'function')
      cancelAnimationFrame(this.stateBatchFrame);
    this.stateBatchTimer = null;
    this.stateBatchFrame = null;
  }

  private queueStateMessage(msg: ServerMessage): void {
    if (msg.type === 'snapshot') this.stateBatch = [];
    this.stateBatch.push(msg);
    const hidden = typeof document !== 'undefined' && document.hidden;
    if (this.stateBatchFrame === null && typeof requestAnimationFrame === 'function' && !hidden) {
      this.stateBatchFrame = requestAnimationFrame(() => this.flushStateBatch());
    }
    if (this.stateBatchTimer === null) {
      this.stateBatchTimer = window.setTimeout(() => this.flushStateBatch(), hidden ? 0 : 100);
    }
  }

  private flushStateBatch(): void {
    if (this.stateBatchTimer !== null) clearTimeout(this.stateBatchTimer);
    if (this.stateBatchFrame !== null && typeof cancelAnimationFrame === 'function')
      cancelAnimationFrame(this.stateBatchFrame);
    this.stateBatchTimer = null;
    this.stateBatchFrame = null;
    if (this.stateBatch.length === 0) return;
    const messages = this.stateBatch;
    this.stateBatch = [];
    if (this.events.onMessages) this.events.onMessages(messages);
    else for (const msg of messages) this.events.onMessage(msg);
  }
}
