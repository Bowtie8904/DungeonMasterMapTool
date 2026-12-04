import { afterEach, describe, expect, it, vi } from 'vitest';
import { pips } from './view';

afterEach(() => vi.unstubAllGlobals());

describe('permanent pips', () => {
  // The v1 death-action routing test was retired with the v1 engine (task M2); death-moves.test.ts runs the live v2 actions.
  it('locks distinct permanent marks and permits only nonpermanent HP pip recovery', () => {
    class Element {
      disabled = false;
      className = '';
      title = '';
      children: Element[] = [];
      dataset = {};
      style = { setProperty: () => {} };
      classList = { toggle: () => {} };
      listeners = new Map<string, () => void>();
      append(child: Element): void { this.children.push(child); }
      setAttribute(): void {}
      addEventListener(event: string, handler: () => void): void { this.listeners.set(event, handler); }
    }
    vi.stubGlobal('document', { createElement: () => new Element() });
    const track = { on: 6, slots: 6, total: 12 };
    const changed = vi.fn();
    const box = pips(track, 'hp', 'red', false, changed, 0, 2) as unknown as Element;
    for (const permanent of box.children.slice(0, 2)) {
      expect(permanent.disabled).toBe(true);
      expect(permanent.className).toContain('permanent-hp');
      expect(permanent.title).toContain('cannot be healed');
      permanent.listeners.get('click')!();
      expect(track.on).toBe(6);
    }
    box.children[2].listeners.get('click')!();
    expect(track.on).toBe(3);
    box.children[2].listeners.get('click')!();
    expect(track.on).toBe(2);
    box.children[0].listeners.get('click')!();
    expect(track.on).toBe(2);
    expect(changed).toHaveBeenCalledTimes(2);
  });
});
