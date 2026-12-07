// Forwards the page's warnings and errors to the host log (POST /api/client-log), so the DM sees what went wrong in a
// player's browser. Fire and forget: nothing waits for it, a failed send is dropped silently, and the host rate-limits.
import { hostFetch } from './api';

/** Lines one page sends per minute at most; the host drops more anyway. */
const MAX_PER_MINUTE = 20;
const MAX_MESSAGE = 1000;

type Level = 'warn' | 'error';
type Send = (level: Level, message: string, page: string) => void;

/** A message as one text: errors with their stack's first line, objects as JSON where they have no better form. */
export function describe(values: unknown[]): string {
  return values.map(value => {
    if (value instanceof Error) {
      const at = value.stack?.split('\n').find(line => line.trim().startsWith('at ')) ?? '';
      return `${value.name}: ${value.message}${at ? ` (${at.trim()})` : ''}`;
    }
    if (typeof value === 'string') return value;
    try { return JSON.stringify(value); } catch { return String(value); }
  }).join(' ').slice(0, MAX_MESSAGE);
}

/** A sender that keeps to {@link MAX_PER_MINUTE} lines a minute and drops a message repeated within the minute. */
export function throttled(send: Send, now: () => number = Date.now): Send {
  let windowStart = 0;
  let count = 0;
  const recent = new Set<string>();
  return (level, message, page) => {
    const time = now();
    if (time - windowStart > 60_000) {
      windowStart = time;
      count = 0;
      recent.clear();
    }
    if (count >= MAX_PER_MINUTE || recent.has(message)) return;
    count++;
    recent.add(message);
    send(level, message, page);
  };
}

function post(level: Level, message: string, page: string): void {
  void hostFetch('/api/client-log', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ level, message, page }),
    keepalive: true,
  }).catch(() => undefined);
}

let installed = false;

/** Wraps console.warn and console.error and reports uncaught errors and rejections; once per page. */
export function installClientLog(page: string): void {
  if (installed || typeof window === 'undefined') return;
  installed = true;
  const send = throttled(post);
  for (const level of ['warn', 'error'] as const) {
    const original = console[level].bind(console);
    console[level] = (...values: unknown[]) => {
      original(...values);
      try { send(level, describe(values), page); } catch { /* the page keeps working without the host log */ }
    };
  }
  window.addEventListener('error', event => send('error', describe([event.error ?? event.message]), page));
  window.addEventListener('unhandledrejection', event => send('error', describe(['Unhandled rejection:', event.reason]), page));
}

/** One button a player pressed: what it says, and where (dialog, list row). */
export interface PressedAction { label: string; context: string }

const CONTROL = 'button, [role="button"], a[href], [role="menuitem"], [role="tab"], [role="switch"], summary, '
  + 'input[type="checkbox"], input[type="radio"], select';
const ROW = 'li, tr, .row, [class*="-row"], [class*="card"]';
const ROW_NAME = 'h1, h2, h3, h4, h5, strong, b, .name, [class*="name"]';

function oneLine(text: string | null | undefined, max = 60): string {
  return (text ?? '').replace(/\s+/g, ' ').trim().slice(0, max);
}

/** The control an event target belongs to, described for the log; null for clicks that press no control. */
export function pressedAction(target: Element): PressedAction | null {
  const control = target.closest(CONTROL);
  if (!control || control instanceof HTMLInputElement && control.type === 'password') return null;
  let label = oneLine(control.getAttribute('aria-label')) || oneLine(control.getAttribute('title'))
    || oneLine((control as HTMLElement).innerText ?? control.textContent);
  if (control instanceof HTMLInputElement) {
    const own = oneLine(control.labels?.[0]?.textContent) || oneLine(control.name);
    label = control.type === 'checkbox' ? `${own || label} ${control.checked ? 'on' : 'off'}` : own || label;
  }
  if (control instanceof HTMLSelectElement) {
    const own = oneLine(control.getAttribute('aria-label')) || oneLine(control.getAttribute('title'))
      || oneLine(control.labels?.[0]?.textContent) || oneLine(control.name);
    label = `${own || 'choice'}: ${oneLine(control.selectedOptions[0]?.textContent)}`;
  }
  if (!label) return null;
  const dialog = oneLine(control.closest('dialog')?.getAttribute('aria-label'));
  const rowElement = control.closest(ROW);
  const rowName = rowElement && !rowElement.contains(control.closest('dialog')) ? oneLine(rowElement.querySelector(ROW_NAME)?.textContent) : '';
  const context = [dialog, rowName && rowName !== label ? rowName : ''].filter(Boolean).join(' / ');
  return { label, context };
}

/** Collects actions and sends them as one batch `delayMs` after the first one. */
export function batched(send: (actions: PressedAction[]) => void, delayMs = 1500,
  timer: (run: () => void, ms: number) => unknown = setTimeout): (action: PressedAction) => void {
  let queue: PressedAction[] = [];
  let pending = false;
  return action => {
    queue.push(action);
    if (pending) return;
    pending = true;
    timer(() => {
      pending = false;
      const batch = queue.slice(0, 30);
      queue = [];
      send(batch);
    }, delayMs);
  };
}

let actionsInstalled = false;

/** Reports the buttons pressed on this page to the host log (POST /api/client-actions), batched and fire and forget. */
export function installActionLog(page: string): void {
  if (actionsInstalled || typeof document === 'undefined') return;
  actionsInstalled = true;
  const report = batched(actions => {
    void hostFetch('/api/client-actions', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ page, actions }),
      keepalive: true,
    }).catch(() => undefined);
  });
  document.addEventListener('click', event => {
    try {
      // A choice list reports its new value on change, not each click that opens it.
      if (!(event.target instanceof Element) || event.target.closest('select')) return;
      const action = pressedAction(event.target);
      if (action) report(action);
    } catch { /* logging never breaks a click */ }
  }, { capture: true });
  document.addEventListener('change', event => {
    try {
      if (!(event.target instanceof HTMLSelectElement)) return;
      const action = pressedAction(event.target);
      if (action) report(action);
    } catch { /* logging never breaks a change */ }
  }, { capture: true });
}
