/** How far the tracked downloads are: files finished of files started, and bytes (total null while a size is unknown). */
export interface LoadSnapshot {
  count: number;
  done: number;
  loaded: number;
  total: number | null;
}

interface Item {
  loaded: number;
  total: number | null;
  done: boolean;
}

/** Counts the bytes and files of image downloads, so the page can show how far a map load is. */
export class LoadProgress {
  private readonly items = new Map<string, Item>();
  /** Runs after every change (a download started, received bytes or finished). */
  onChange: () => void = () => {};

  begin(url: string): void {
    this.items.set(url, { loaded: 0, total: null, done: false });
    this.onChange();
  }

  bytes(url: string, loaded: number, total: number | null): void {
    const item = this.items.get(url);
    if (!item || item.done) return;
    item.loaded = loaded;
    item.total = total !== null && total >= loaded ? total : null;
    this.onChange();
  }

  finish(url: string): void {
    const item = this.items.get(url);
    if (!item || item.done) return;
    item.done = true;
    if (item.total === null) item.total = item.loaded;
    item.loaded = item.total;
    this.onChange();
  }

  get pending(): number {
    let pending = 0;
    for (const item of this.items.values()) if (!item.done) pending++;
    return pending;
  }

  snapshot(): LoadSnapshot {
    let done = 0;
    let loaded = 0;
    let total: number | null = 0;
    for (const item of this.items.values()) {
      if (item.done) done++;
      loaded += item.loaded;
      total = total === null || item.total === null ? null : total + item.total;
    }
    return { count: this.items.size, done, loaded, total };
  }

  /** Forgets finished downloads, so the next map load counts from zero. */
  forgetFinished(): void {
    for (const [url, item] of this.items) if (item.done) this.items.delete(url);
  }
}

/**
 * Downloads {@code url} as a blob, reporting received bytes (total from Content-Length, or null). Rejects on a failed
 * response, so the caller can fall back to a plain image load.
 */
export async function downloadWithProgress(url: string, onBytes: (loaded: number, total: number | null) => void): Promise<Blob> {
  const response = await fetch(url, { credentials: 'same-origin' });
  if (!response.ok) throw new Error(`${response.status}`);
  const header = Number(response.headers.get('Content-Length'));
  const total = Number.isFinite(header) && header > 0 ? header : null;
  const type = response.headers.get('Content-Type') ?? '';
  if (!response.body) {
    const blob = await response.blob();
    onBytes(blob.size, blob.size);
    return blob;
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let loaded = 0;
  onBytes(0, total);
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    loaded += value.byteLength;
    onBytes(loaded, total);
  }
  return new Blob(chunks as BlobPart[], { type });
}
