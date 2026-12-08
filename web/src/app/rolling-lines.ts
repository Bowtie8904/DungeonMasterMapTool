import { el } from '../core/dom';
import { sharedText } from '../daggerheart/text-catalog';

/**
 * The "Kael is rolling" lines at the end of the chat log, one per physical throw whose dice are still on the tray. A line
 * goes when the throw's roll card arrives (or the throw is dropped); the card then takes its place at the end of the log.
 * The lines live outside the log entries, so the chat filter, the history and the DM page never see them.
 */
export class RollingLines {
  readonly element = el('div', { class: 'chat-rolling' });
  private readonly lines = new Map<string, HTMLElement>();

  /** @param changed called after a line came or went (the chat keeps following the latest message). */
  constructor(private readonly changed: () => void = () => {}) {}

  get size(): number { return this.lines.size; }

  start(throwId: string, rollerName: string): void {
    if (this.lines.has(throwId)) return;
    const dots = el('span', { class: 'chat-rolling-dots' }, el('i'), el('i'), el('i'));
    dots.setAttribute('aria-hidden', 'true');
    const line = el('div', { class: 'chat-rolling-line', role: 'status' }, dots,
      el('span', {}, sharedText('chat.rolling', { name: rollerName })));
    line.dataset.throwId = throwId;
    this.lines.set(throwId, line);
    this.element.append(line);
    this.changed();
  }

  finish(throwId: string): void {
    const line = this.lines.get(throwId);
    if (!line) return;
    this.lines.delete(throwId);
    line.remove();
    this.changed();
  }

  clear(): void {
    if (!this.lines.size) return;
    for (const line of this.lines.values()) line.remove();
    this.lines.clear();
    this.changed();
  }
}
