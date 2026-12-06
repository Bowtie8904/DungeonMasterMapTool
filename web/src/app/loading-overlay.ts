import { el } from '../core/dom';
import { sharedText } from '../daggerheart/text-catalog';
import { LoadProgress, type LoadSnapshot } from '../map/load-progress';

/** How long a load must take before the screen appears, so fast connections never see it flash. */
const SHOW_DELAY_MS = 300;
const MB = 1024 * 1024;

type Phase = 'idle' | 'joining' | 'map';

/**
 * The loading screen over the map: while the page joins the session (texts, socket, first state) and while a map's
 * images download, with a bar and the megabytes received. Before the shared texts are loaded it shows the spinner only.
 */
export class LoadingOverlay {
  readonly progress = new LoadProgress();
  private readonly label = el('div', { class: 'map-loading-label' });
  private readonly fill = el('div', { class: 'map-loading-fill' });
  private readonly bar = el('div', { class: 'map-loading-bar indeterminate', role: 'progressbar' }, this.fill);
  private readonly detail = el('div', { class: 'map-loading-detail' });
  readonly element = el('div', { class: 'map-loading hidden', role: 'status', ariaLive: 'polite' },
    el('div', { class: 'map-loading-card' }, el('div', { class: 'map-loading-spinner' }), this.label, this.bar, this.detail));
  private phase: Phase = 'idle';
  private textsReady = false;
  private showTimer = 0;
  private renderQueued = false;
  /** Set once the map view had two frames to request the new map's images. */
  private settled = false;
  private settleToken = 0;

  constructor() {
    this.bar.setAttribute('aria-valuemin', '0');
    this.bar.setAttribute('aria-valuemax', '100');
    this.progress.onChange = () => {
      this.scheduleRender();
      this.checkDone();
    };
  }

  /** The page starts joining the session. */
  joining(): void {
    this.enter('joining');
  }

  /** The shared texts arrived: the screen can name what it waits for. */
  texts(): void {
    this.textsReady = true;
    this.scheduleRender();
  }

  /** A new map (or level) is shown: wait for its images. */
  mapChanged(): void {
    this.progress.forgetFinished();
    this.enter('map');
    this.settled = false;
    const token = ++this.settleToken;
    requestAnimationFrame(() => requestAnimationFrame(() => {
      if (token !== this.settleToken) return;
      this.settled = true;
      this.checkDone();
    }));
  }

  dispose(): void {
    this.finish();
    this.progress.onChange = () => {};
  }

  private enter(phase: Phase): void {
    this.phase = phase;
    this.scheduleRender();
    if (!this.element.classList.contains('hidden') || this.showTimer) return;
    this.showTimer = window.setTimeout(() => {
      this.showTimer = 0;
      if (this.phase !== 'idle') this.element.classList.remove('hidden');
    }, SHOW_DELAY_MS);
  }

  private checkDone(): void {
    if (this.phase === 'map' && this.settled && this.progress.pending === 0) this.finish();
  }

  private finish(): void {
    this.phase = 'idle';
    this.settleToken++;
    window.clearTimeout(this.showTimer);
    this.showTimer = 0;
    this.element.classList.add('hidden');
  }

  private scheduleRender(): void {
    if (this.renderQueued) return;
    this.renderQueued = true;
    requestAnimationFrame(() => {
      this.renderQueued = false;
      this.render();
    });
  }

  private render(): void {
    if (this.phase === 'idle') return;
    const snapshot = this.progress.snapshot();
    const fraction = this.phase === 'map' ? progressFraction(snapshot) : null;
    this.label.textContent = !this.textsReady ? ''
      : sharedText(this.phase === 'map' ? 'app.loading.map' : 'app.loading.joining');
    this.detail.textContent = this.textsReady && this.phase === 'map' ? detailText(snapshot) : '';
    this.bar.classList.toggle('indeterminate', fraction === null);
    this.fill.style.width = fraction === null ? '' : `${Math.round(fraction * 100)}%`;
    if (fraction === null) this.bar.removeAttribute('aria-valuenow');
    else this.bar.setAttribute('aria-valuenow', String(Math.round(fraction * 100)));
  }
}

/** Bytes when every size is known, else finished files; null before anything is counted. */
export function progressFraction(s: LoadSnapshot): number | null {
  if (s.total !== null && s.total > 0) return Math.min(1, s.loaded / s.total);
  if (s.count > 0) return s.done / s.count;
  return null;
}

export function detailText(s: LoadSnapshot): string {
  if (s.count === 0) return '';
  if (s.total !== null && s.total > 0)
    return sharedText('app.loading.bytes', { loaded: (s.loaded / MB).toFixed(1), total: (s.total / MB).toFixed(1) });
  return sharedText('app.loading.files', { done: String(s.done), count: String(s.count) });
}
