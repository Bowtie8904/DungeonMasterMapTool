import { beforeEach, describe, expect, it, vi } from 'vitest';
import { applyUiScale, autoUiScale, cssViewport, setUiSizeFactor, toCssPx, UI_SIZE_KEY, uiScale, uiSizeFactor } from './ui-scale';

const store = new Map<string, string>();
vi.stubGlobal('localStorage', {
  getItem: (k: string) => store.get(k) ?? null,
  setItem: (k: string, v: string) => void store.set(k, v),
});

/** A window of `width` x `height` with a root element that records its style properties. */
function fakeWindow(width: number, height: number, opener: unknown = null) {
  const props = new Map<string, string>();
  const events: string[] = [];
  return {
    props, events,
    win: {
      innerWidth: width, innerHeight: height, opener, closed: false,
      document: { documentElement: { style: {
        setProperty: (k: string, v: string) => void props.set(k, v),
        getPropertyValue: (k: string) => props.get(k) ?? '',
      } } },
      dispatchEvent: (event: Event) => { events.push(event.type); return true; },
    } as unknown as Window,
  };
}

describe('UI scale', () => {
  beforeEach(() => store.clear());

  it('is 1 on the 1920x1080 reference and follows the tighter side on larger viewports', () => {
    expect(autoUiScale(1920, 1080)).toBe(1);
    expect(autoUiScale(2560, 1440)).toBeCloseTo(4 / 3);
    expect(autoUiScale(3840, 2160)).toBe(2);
    expect(autoUiScale(3440, 1440)).toBeCloseTo(1440 / 1080);
  });

  it('never shrinks small screens and stops growing at 2.5', () => {
    expect(autoUiScale(1366, 768)).toBe(1);
    expect(autoUiScale(7680, 4320)).toBe(2.5);
    expect(autoUiScale(0, 0)).toBe(1);
  });

  it('multiplies the automatic scale by the player UI size and ignores unknown values', () => {
    expect(uiSizeFactor()).toBe(1);
    setUiSizeFactor(1.25);
    expect(store.get(UI_SIZE_KEY)).toBe('1.25');
    expect(uiSizeFactor()).toBe(1.25);
    setUiSizeFactor(3);
    expect(uiSizeFactor()).toBe(1.25);
    store.set(UI_SIZE_KEY, 'large');
    expect(uiSizeFactor()).toBe(1);
  });

  it('writes the scale to --ui-zoom and converts viewport pixels to CSS pixels', () => {
    const { win, props, events } = fakeWindow(2560, 1440);
    store.set(UI_SIZE_KEY, '0.9');
    expect(applyUiScale(win)).toBe(true);
    expect(props.get('--ui-zoom')).toBe('1.2');
    expect(uiScale()).toBe(1.2);
    expect(events).toEqual(['dmmt-ui-scale']);
    expect(toCssPx(600)).toBe(500);
    expect(cssViewport(win)).toEqual({ width: 2560 / 1.2, height: 1200 });
    expect(applyUiScale(win)).toBe(false);
  });

  it('lets a pop-out follow the map window that opened it', () => {
    const opener = { innerWidth: 3840, innerHeight: 2160 };
    const { win, props } = fakeWindow(900, 900, opener);
    applyUiScale(win);
    expect(props.get('--ui-zoom')).toBe('2');
  });
});
