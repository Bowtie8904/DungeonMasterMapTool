// Timings of the page's own work, summed up and sent to the host log about once a minute (POST /api/client-timings), so a
// slow player page or DM chat shows up next to the host's own timings: main-thread stalls (a 100 ms probe that measures how
// late it runs), server messages by type, and the phases of a sheet commit. Fire and forget, like the client log. It imports
// nothing, so any module can record a timing without an import cycle; the page passes in how a report is sent.

/** How often the probe runs; a probe this much later than due means the main thread was busy. */
const PROBE_MS = 100;
/** A probe at least this late counts as a stall. */
const STALL_MS = 50;
/** A single sample this long is listed by itself in the report. */
const SLOW_MS = 100;
const MAX_SLOW = 10;
const REPORT_MS = 60_000;

interface Stat { count: number; total: number; max: number }

/** One report: per operation count, total and maximum (milliseconds), and the slowest single samples. */
export interface TimingReport {
  seconds: number;
  ops: Record<string, Stat>;
  slow: { name: string; ms: number }[];
}

/** Collects samples; {@link take} hands out a report and starts over. */
export class TimingCollector {
  private stats = new Map<string, Stat>();
  private slow: { name: string; ms: number }[] = [];
  private since: number;

  constructor(private readonly now: () => number = () => performance.now()) {
    this.since = now();
  }

  record(name: string, ms: number): void {
    const stat = this.stats.get(name) ?? { count: 0, total: 0, max: 0 };
    stat.count++;
    stat.total += ms;
    stat.max = Math.max(stat.max, ms);
    this.stats.set(name, stat);
    if (ms >= SLOW_MS) {
      this.slow.push({ name, ms: Math.round(ms) });
      this.slow.sort((a, b) => b.ms - a.ms);
      this.slow.length = Math.min(this.slow.length, MAX_SLOW);
    }
  }

  /** The samples since the last report (null when there were none), rounded to whole milliseconds. */
  take(): TimingReport | null {
    const time = this.now();
    if (this.stats.size === 0) {
      this.since = time;
      return null;
    }
    const ops: Record<string, Stat> = {};
    for (const [name, stat] of this.stats)
      ops[name] = { count: stat.count, total: Math.round(stat.total), max: Math.round(stat.max) };
    const report = { seconds: Math.round((time - this.since) / 1000), ops, slow: this.slow };
    this.stats = new Map();
    this.slow = [];
    this.since = time;
    return report;
  }
}

const collector = new TimingCollector();

/** Records one sample of {@code name}. */
export function recordTiming(name: string, ms: number): void {
  collector.record(name, ms);
}

/** Runs {@code work} and records how long it took under {@code name}. */
export function timed<T>(name: string, work: () => T): T {
  const start = performance.now();
  try {
    return work();
  } finally {
    collector.record(name, performance.now() - start);
  }
}

let installed = false;

/** Starts the stall probe and the reports, which `send` delivers (the page posts them to the host); once per page. */
export function installClientTimings(page: string, send: (body: string) => void): void {
  if (installed || typeof window === 'undefined') return;
  installed = true;
  let last = performance.now();
  window.setInterval(() => {
    const time = performance.now();
    const late = time - last - PROBE_MS;
    last = time;
    // A hidden page's timers are throttled by the browser: that is not the page being busy.
    if (!document.hidden && late >= STALL_MS) collector.record('main thread stall', late);
  }, PROBE_MS);
  window.setInterval(() => {
    const report = collector.take();
    if (!report) return;
    send(JSON.stringify({ page, ...report }));
  }, REPORT_MS);
}
