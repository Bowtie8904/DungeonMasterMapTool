import { el } from '../core/dom';
import { renderCountdowns } from '../countdowns';
import type { Countdown, ServerMessage } from '../protocol';
import { rosterPlayerName } from '../roster';

export type ConnectionStatus = 'connecting' | 'open' | 'closed' | 'kicked' | 'unauthorized';

/**
 * The status overlays on the map: the connected players with their ping, the connection status, the GM's Fear, the
 * countdowns and the pause banner.
 */
export class StatusOverlays {
  readonly roster = el('aside', { class: 'players-overlay' });
  readonly fear = el('aside', { class: 'fear-overlay hidden', role: 'status' });
  readonly countdowns = el('aside', { class: 'countdowns-overlay hidden', role: 'status', ariaLabel: 'Countdowns' });
  readonly banner = el(
    'div',
    { class: 'banner hidden', role: 'status' },
    el('span', { class: 'banner-icon' }, '⏸'),
    el(
      'span',
      { class: 'banner-text' },
      el('strong', {}, 'Game paused by the DM'),
      el('small', {}, 'Token movement is restricted.')
    ),
  );
  private readonly status = el('span', { class: 'status connecting', role: 'status', ariaLabel: 'Connection status' }, 'connecting');
  private readonly rosterHeading = el('div', { class: 'roster-heading' }, el('span', {}, 'CONNECTED PLAYERS'), this.status);

  constructor() {
    this.roster.setAttribute('aria-label', 'Connected players and ping to host');
    this.roster.append(this.rosterHeading);
  }

  setStatus(s: ConnectionStatus): void {
    this.status.textContent = s === 'open' ? 'online' : s === 'closed' ? 'reconnecting...' : s;
    this.status.className = `status ${s}`;
  }

  /** Shows "reconnecting..." while the shared texts cannot be loaded. */
  setReconnecting(): void {
    this.status.textContent = 'reconnecting...';
  }

  renderRoster(msg: Extract<ServerMessage, { type: 'roster' }>): void {
    this.roster.replaceChildren(this.rosterHeading,
      el('div', { class: 'player-row' }, colorDot(msg.dmColor),
        el('span', { class: 'player-name' }, 'Gamemaster'), el('span', {}, 'Host')),
      ...msg.players.map(p => el('div', { class: 'player-row' },
        colorDot(p.color),
        el('span', { class: 'player-name' }, rosterPlayerName(p)),
        el('span', {}, p.pingMs < 0 ? '--' : `${p.pingMs} ms`))));
  }

  /** Up to 12 filled/empty tokens; hidden when the host does not send a Fear count. */
  renderFear(fear: number | undefined): void {
    if (fear === undefined) {
      this.fear.classList.add('hidden');
      return;
    }
    const value = Math.max(0, Math.min(12, Math.floor(fear)));
    this.fear.classList.remove('hidden');
    this.fear.setAttribute('aria-label', `GM Fear: ${value} of 12`);
    const tokens = Array.from({ length: 12 }, (_, i) => el('span', { class: i < value ? 'fear-token filled' : 'fear-token' }));
    this.fear.replaceChildren(
      el('div', { class: 'fear-heading' }, el('span', {}, 'FEAR'), el('strong', {}, String(value))),
      el('div', { class: 'fear-tokens' }, ...tokens),
    );
  }

  renderCountdowns(countdowns: Countdown[] | undefined): void {
    renderCountdowns(this.countdowns, countdowns);
  }

  showPaused(paused: boolean): void {
    this.banner.classList.toggle('hidden', !paused);
  }
}

function colorDot(color?: string): HTMLElement {
  const dot = el('span', { class: 'account-color-dot' });
  dot.setAttribute('aria-hidden', 'true');
  if (color && /^#[0-9a-f]{6}$/i.test(color)) dot.style.backgroundColor = color;
  return dot;
}
