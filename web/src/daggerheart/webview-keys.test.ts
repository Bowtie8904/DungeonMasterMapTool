import { afterEach, describe, expect, it, vi } from 'vitest';
import { emptyCharacter } from './data';
import { openTestingEditor } from './testing-view';

vi.mock('./rules', async importOriginal => ({
  ...await importOriginal<typeof import('./rules')>(),
  loadRulesData: async () => ({ classes: [], ancestries: [], communities: [], transformations: [] }),
}));

class Element {
  children: Array<Element | string> = [];
  isConnected = true;
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  addEventListener(): void {}
  remove(): void { this.isConnected = false; }
}

afterEach(() => vi.unstubAllGlobals());

describe('dialogs in the DM WebView (KeyboardEvent.key empty, only keyCode set)', () => {
  const open = async () => {
    const handlers = new Set<(event: KeyboardEvent) => void>();
    vi.stubGlobal('document', {
      createElement: (tag: string) => new Element(tag),
      addEventListener: (_: string, handler: (event: KeyboardEvent) => void) => handlers.add(handler),
      removeEventListener: (_: string, handler: (event: KeyboardEvent) => void) => handlers.delete(handler),
    });
    const body = new Element('body');
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true });
    await openTestingEditor({ ownerDocument: { body } } as unknown as HTMLElement, c, () => {});
    const overlay = body.children[0] as Element;
    const press = (event: Partial<KeyboardEvent>) => handlers.forEach(handler => handler(event as KeyboardEvent));
    return { overlay, press, handlers };
  };

  it('closes on Escape sent as keyCode 27 only', async () => {
    const { overlay, press, handlers } = await open();
    press({ key: '', code: '', keyCode: 13 });
    expect(overlay.isConnected).toBe(true);
    press({ key: '', code: '', keyCode: 27 });
    expect(overlay.isConnected).toBe(false);
    expect(handlers.size).toBe(0);
  });

  it('still closes on a normal browser Escape', async () => {
    const { overlay, press } = await open();
    press({ key: 'Escape', keyCode: 27 });
    expect(overlay.isConnected).toBe(false);
  });
});
