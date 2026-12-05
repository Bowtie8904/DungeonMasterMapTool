import { afterEach, describe, expect, it, vi } from 'vitest';
import { emptyCharacter } from './data';
import { openTestingEditor } from './testing-view';

vi.mock('./rules', async importOriginal => ({
  ...await importOriginal<typeof import('./rules')>(),
  loadRulesData: async () => ({ classes: [], ancestries: [], communities: [], transformations: [] }),
}));

type Listener = (event: Omit<Partial<KeyboardEvent>, 'target'> & { target?: unknown; preventDefault(): void }) => void;

class Element {
  children: Array<Element | string> = [];
  isConnected = true;
  disabled = false;
  listeners = new Map<string, Listener[]>();
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  addEventListener(type: string, handler: Listener): void { this.listeners.set(type, [...this.listeners.get(type) ?? [], handler]); }
  remove(): void { this.isConnected = false; }
  setAttribute(): void {}
  contains(): boolean { return true; }
  click(): void { if (!this.disabled) this.listeners.get('click')?.forEach(handler => handler({ preventDefault() {} })); }
  showModal(): void {}
  close(): void { this.listeners.get('close')?.forEach(handler => handler({ preventDefault() {} })); }
}

afterEach(() => vi.unstubAllGlobals());

describe('dialogs in the DM WebView (KeyboardEvent.key empty, only keyCode set)', () => {
  const open = async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag) });
    const body = new Element('body');
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true });
    await openTestingEditor({ ownerDocument: { body } } as unknown as HTMLElement, c, () => {});
    const dialog = body.children[0] as Element;
    const press = (event: Partial<KeyboardEvent>) => dialog.listeners.get('keydown')?.forEach(handler =>
      handler({ target: dialog, shiftKey: false, ctrlKey: false, altKey: false, metaKey: false, ...event, preventDefault() {} }));
    return { dialog, press };
  };

  it('closes on Escape sent as keyCode 27 only', async () => {
    const { dialog, press } = await open();
    press({ key: '', code: '', keyCode: 13 });
    expect(dialog.isConnected).toBe(true);
    press({ key: '', code: '', keyCode: 27 });
    expect(dialog.isConnected).toBe(false);
  });

  it('still closes on a normal browser Escape', async () => {
    const { dialog, press } = await open();
    press({ key: 'Escape', keyCode: 27 });
    expect(dialog.isConnected).toBe(false);
  });
});
