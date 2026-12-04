const MAX_TILES = 128;

/** Decoded images of the map: whole images stay cached, pyramid tiles live in a small LRU. */
export class ImageCache {
  private images = new Map<string, HTMLImageElement>();
  private tiles = new Map<string, HTMLImageElement>();

  /** {@code onLoad} runs whenever an image finishes loading, so the view can redraw. */
  constructor(private readonly onLoad: () => void) {}

  image(url: string): HTMLImageElement {
    let img = this.images.get(url);
    if (!img) {
      img = new Image();
      img.onload = this.onLoad;
      img.src = url;
      this.images.set(url, img);
    }
    return img;
  }

  /** An already requested image, without starting a load. */
  cached(url: string): HTMLImageElement | undefined {
    return this.images.get(url);
  }

  /** Pyramid tiles live in a small LRU so panning a huge map does not keep every decoded tile alive. */
  tile(url: string): HTMLImageElement {
    let img = this.tiles.get(url);
    if (img) {
      this.tiles.delete(url);
      this.tiles.set(url, img);
      return img;
    }
    img = new Image();
    img.decoding = 'async';
    img.onload = this.onLoad;
    img.src = url;
    this.tiles.set(url, img);
    while (this.tiles.size > MAX_TILES) {
      const oldest = this.tiles.keys().next().value as string;
      const evicted = this.tiles.get(oldest);
      this.tiles.delete(oldest);
      if (evicted) evicted.src = '';
    }
    return img;
  }

  clear(): void {
    this.images.clear();
    this.tiles.clear();
  }
}

/** True once an image has decoded pixels to draw. */
export function drawable(img: HTMLImageElement | null | undefined): img is HTMLImageElement {
  return !!img && img.complete && img.naturalWidth > 0;
}
