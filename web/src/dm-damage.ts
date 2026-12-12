// The DM's Apply damage window (`/?dm-damage=1&roll=<request>#<DM chat token>`, docs/DM_CHAT.md "Apply damage"): the DM app
// opens it in its own map window when the DM chat's Apply damage button is clicked, so the picker never squeezes into the
// chat's narrow WebView. It talks to the host over a DM chat socket: `dmDamageTargets` for the adversaries, `dmApplyDamage`.
import { el } from './core/dom';
import { startSession } from './core/session';
import { hostFetch } from './api';
import { installHostTexts, retryTexts } from './daggerheart/text-catalog';
import { backoffDelay } from './net';
import { randomId } from './random-id';
import { applyDamageForm, parseApplyDamageRequest, type ApplyDamageRequest, type DamageTargets } from './dm-apply-damage';
import type { SocketLike } from './dm-chat';

/** The bridge the DM app injects as `window.dmDamageHost`. */
export interface DmDamageHostBridge { done?(): void }

type Message = { type: string; reqId?: string | number; ok?: boolean; error?: string; reason?: string } & Partial<DamageTargets>;

/** The window's page: asks for the targets, shows the form, sends the hits and closes the window once they were applied. */
export class DmDamagePage {
  readonly element = el('div', { class: 'apply-damage-page' });
  private socket: SocketLike | null = null;
  private targets: DamageTargets | null = null;
  private readonly waiting = new Map<string, (error: string | undefined) => void>();

  constructor(private token: string, private request: ApplyDamageRequest | null, private createSocket: (url: string) => SocketLike,
              private host: () => DmDamageHostBridge | undefined = () => undefined) {}

  start(): void {
    if (!this.token || !this.request) {
      this.show('This window lost its roll. Close it and click Apply damage on the roll again.');
      return;
    }
    this.show('Reading the adversaries on your map...');
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const socket = this.createSocket(`${proto}//${location.host}/ws?dm-chat=${encodeURIComponent(this.token)}`);
    this.socket = socket;
    socket.onopen = () => void this.load();
    socket.onmessage = event => {
      let message: Message;
      try { message = JSON.parse(String(event.data)) as Message; } catch { return; }
      this.handle(message);
    };
    socket.onclose = () => {
      if (this.socket !== socket) return;
      this.socket = null;
      for (const resolve of this.waiting.values()) resolve('The connection to the host was lost.');
      this.waiting.clear();
    };
  }

  stop(): void {
    const socket = this.socket;
    this.socket = null;
    socket?.close();
  }

  handle(message: Message): void {
    if (message.type === 'dmDamageTargets') this.targets = { targets: message.targets ?? [], ...message.fromToken && { fromToken: true } };
    else if (message.type === 'dmResult' && message.reqId !== undefined) {
      const resolve = this.waiting.get(String(message.reqId));
      this.waiting.delete(String(message.reqId));
      resolve?.(message.ok ? undefined : message.error ?? 'The command failed.');
    } else if (message.type === 'kicked') this.close();
  }

  private async load(): Promise<void> {
    const request = this.request!;
    const error = await this.send({ type: 'dmDamageTargets', actorId: request.actorId ?? null });
    if (error || !this.targets) {
      this.show(error ?? 'The adversaries on your map could not be read.');
      return;
    }
    const form = applyDamageForm({ ...request, targets: this.targets,
      apply: hits => this.send({ type: 'dmApplyDamage', ...request.id !== undefined && { id: request.id, ts: request.ts }, hits }),
      close: () => this.close() });
    this.element.replaceChildren(form);
    // Focus the form, not a row: Escape and Enter work at once, and no row looks highlighted before the DM picks one.
    form.focus();
  }

  private send(command: Record<string, unknown>): Promise<string | undefined> {
    if (!this.socket || this.socket.readyState !== 1) return Promise.resolve('Not connected to the host.');
    const reqId = randomId();
    this.socket.send(JSON.stringify({ ...command, reqId }));
    return new Promise(resolve => this.waiting.set(reqId, resolve));
  }

  private close(): void {
    this.stop();
    const host = this.host();
    if (host?.done) host.done();
    else window.close();
  }

  private show(text: string): void {
    this.element.replaceChildren(el('p', { class: 'hint apply-damage-state' }, text));
  }
}

/** Entry for `/?dm-damage=1`: reads and strips the token, loads the shared texts (severity names), then starts. */
export function startDmDamage(root: HTMLElement): DmDamagePage {
  const token = location.hash.slice(1);
  const request = parseApplyDamageRequest(new URLSearchParams(location.search).get('roll'));
  history.replaceState(null, '', location.pathname + location.search);
  startSession({ dmSheetToken: token });
  document.title = 'Apply damage';
  const page = new DmDamagePage(token, request, url => new WebSocket(url) as unknown as SocketLike,
    () => (window as unknown as { dmDamageHost?: DmDamageHostBridge }).dmDamageHost);
  root.replaceChildren(page.element);
  window.addEventListener('pagehide', () => page.stop(), { once: true });
  void retryTexts(() => installHostTexts(path => hostFetch(path)), error => console.warn(`${error.message} Retrying...`), backoffDelay)
    .then(() => page.start(), (error: Error) => { root.replaceChildren(el('p', { class: 'error', role: 'alert' }, error.message)); });
  return page;
}
