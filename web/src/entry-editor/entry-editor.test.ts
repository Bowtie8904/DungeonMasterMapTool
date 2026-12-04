// Task CE4: the editor screens with a mocked host: loading, editing, Save (PUT with the revision), the 409 conflict and its reload,
// the host's 400 diagnostics, Save as new (unique name, POST), the checks' "Go to the step" and the expert JSON view.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, settle, type FakeDom, type FakeElement } from '../automation-v2/test-dom';
import { EntryEditor } from './entry-editor';
import type { EditorHttp, HttpResult } from './host-api';

const entry = () => ({
  id: 'test-card', name: 'Test Card', cardType: 'Ability', domain: 'Bone', level: 1, recall: 0, text: 'Spend Hope.',
  automation: {
    rules: [{
      id: 'r1', label: 'Test Card', trigger: { type: 'action' }, texts: { button: 'Test Card', reportTitle: 'Test Card' },
      steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }],
    }],
  },
});

interface Call { method: string; url: string; body?: unknown }

interface Host { setStored(value: ReturnType<typeof entry>, rev: string): void }
function host(answers: Partial<Record<string, (body: unknown, self: Host) => HttpResult>> = {}) {
  const calls: Call[] = [];
  let revision = 'rev-1';
  let stored = entry();
  const self: Host = { setStored: (value, rev) => { stored = value; revision = rev; } };
  const http: EditorHttp = async (method, url, body) => {
    calls.push({ method, url, ...body !== undefined && { body: structuredClone(body) } });
    const custom = answers[`${method} ${url}`];
    if (custom) return custom(body, self);
    if (url === '/api/compendium') return { status: 200, body: { categories: [{ category: 'domain-cards', label: 'Domain cards', count: 2 }] } };
    if (url === '/api/compendium/domain-cards')
      return { status: 200, body: { entries: [{ id: 'test-card', name: 'Test Card', domain: 'Bone', level: 1 }, { id: 'other', name: 'Other Card' }] } };
    if (method === 'GET' && url === '/api/dm/catalog/domain-cards/entries/test-card') return { status: 200, body: { id: 'test-card', revision, entry: stored } };
    if (method === 'PUT' && url === '/api/dm/catalog/domain-cards/entries/test-card') {
      stored = (body as { entry: typeof stored }).entry;
      revision = 'rev-2';
      return { status: 200, body: { id: 'test-card', revision, file: 'domain-cards/test-card.json' } };
    }
    return { status: 404, body: { error: 'Not found' } };
  };
  return { http, calls };
}

const byFocus = (root: FakeElement, key: string) => root.all().find(node => node.dataset.focus === key)!;
async function type(node: FakeElement, value: string): Promise<void> { node.value = value; await node.dispatch('input'); }

describe('entry editor screens', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  async function opened(answers?: Parameters<typeof host>[0]) {
    const mock = host(answers);
    const editor = new EntryEditor(mock.http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    expect(root.text()).toContain('Test Card');
    await root.buttons().find(button => button.text().startsWith('Test Card'))!.click();
    await settle();
    expect(editor.current?.revision).toBe('rev-1');
    return { ...mock, editor, root };
  }

  it('lists the category\'s entries, edits the name and saves it with the revision', async () => {
    const { editor, root, calls } = await opened();
    const save = root.buttons('Save')[0];
    expect(save.disabled).toBe(true);
    await type(byFocus(root, '/name'), 'Bone Card');
    expect(root.text()).toContain('Unsaved changes');
    expect(save.disabled).toBe(false);
    await save.click();
    await settle();
    const put = calls.find(call => call.method === 'PUT')!;
    expect(put.url).toBe('/api/dm/catalog/domain-cards/entries/test-card');
    expect(put.body).toEqual({ revision: 'rev-1', entry: { ...entry(), name: 'Bone Card' } });
    expect(Object.keys((put.body as { entry: object }).entry)).toEqual(Object.keys(entry()));
    expect(editor.current?.revision).toBe('rev-2');
    expect(editor.current?.dirty()).toBe(false);
    expect(root.text()).toContain('Saved.');
  });

  it('blocks Save while a check reports an error, and offers the fix', async () => {
    const { editor, root } = await opened();
    editor.current!.set('/automation/rules/0/texts/button', undefined);
    expect(root.buttons('Save')[0].disabled).toBe(true);
    expect(root.text()).toContain('Fix the problems marked in red first.');
    const fix = root.buttons('Use “Test Card”')[0];
    await fix.click();
    expect(editor.current?.entry).toEqual(entry());
    expect(root.buttons('Save')[0].disabled).toBe(false);
    expect(root.text()).toContain('No problems found');
  });

  it('tells the GM when someone else changed the entry and reloads it on request', async () => {
    const { editor, root, calls } = await opened({
      'PUT /api/dm/catalog/domain-cards/entries/test-card': (_, self) => {
        self.setStored({ ...entry(), text: 'Changed elsewhere.' }, 'rev-9');
        return { status: 409, body: { error: 'domain-cards/test-card.json changed since you opened it' } };
      },
    });
    await type(byFocus(root, '/text'), 'Mine.');
    await root.buttons('Save')[0].click();
    await settle();
    const dialog = openDialog(dom.body as unknown as FakeElement, 'Someone else changed this entry')!;
    expect(dialog.text()).toContain('your changes were not saved');
    await dialog.buttons('Reload the entry')[0].click();
    await settle();
    expect(editor.current?.revision).toBe('rev-9');
    expect(editor.current?.entry.text).toBe('Changed elsewhere.');
    expect(editor.current?.dirty()).toBe(false);
    expect(calls.filter(call => call.method === 'PUT')).toHaveLength(1);
  });

  it('keeps editing after a conflict when the GM says so', async () => {
    const { editor, root } = await opened({ 'PUT /api/dm/catalog/domain-cards/entries/test-card': () => ({ status: 409, body: { error: 'changed' } }) });
    await type(byFocus(root, '/text'), 'Mine.');
    await root.buttons('Save')[0].click();
    await settle();
    await openDialog(dom.body as unknown as FakeElement, 'Someone else changed this entry')!.buttons('Keep editing')[0].click();
    await settle();
    expect(editor.current?.entry.text).toBe('Mine.');
    expect(editor.current?.dirty()).toBe(true);
  });

  it('shows the host\'s diagnostics when it refuses a save', async () => {
    const { root } = await opened({
      'PUT /api/dm/catalog/domain-cards/entries/test-card': () => ({ status: 400, body: { error: 'Invalid', diagnostics: [
        { entryId: 'test-card', entryName: 'Test Card', path: '/automation/rules/0/steps/0/amount', message: 'Expected a number' }] } }),
    });
    await type(byFocus(root, '/text'), 'Mine.');
    await root.buttons('Save')[0].click();
    await settle();
    expect(root.text()).toContain('The host refused to save');
    expect(root.text()).toContain('step 1, Spend: How much');
  });

  it('saves as a new entry under a new, unique name', async () => {
    const { root, calls, editor } = await opened({
      'POST /api/dm/catalog/domain-cards/entries': () => ({ status: 200, body: { id: 'bone-card', revision: 'rev-new', file: 'domain-cards/bone-card.json' } }),
      'GET /api/dm/catalog/domain-cards/entries/bone-card': () => ({ status: 200, body: { id: 'bone-card', revision: 'rev-new', entry: { ...entry(), id: 'bone-card', name: 'Bone Card', text: 'Mine.' } } }),
    });
    await type(byFocus(root, '/text'), 'Mine.');
    await root.buttons('Save as new…')[0].click();
    const dialog = openDialog(dom.body as unknown as FakeElement, 'Save as a new entry')!;
    const name = dialog.querySelector('input')!;
    name.value = ' other card ';
    await dialog.buttons('Save as new')[0].click();
    expect(dialog.text()).toContain('A domain card with this name already exists.');
    expect(calls.some(call => call.method === 'POST')).toBe(false);
    name.value = 'Bone Card';
    await dialog.buttons('Save as new')[0].click();
    await settle();
    const post = calls.find(call => call.method === 'POST')!;
    expect(post.body).toEqual({ name: 'Bone Card', entry: { ...entry(), text: 'Mine.' } });
    expect(editor.current?.id).toBe('bone-card');
    expect(editor.current?.dirty()).toBe(false);
  });

  it('goes to the step a check points at, and the expert view refuses invalid JSON', async () => {
    const { editor, root } = await opened();
    editor.current!.set('/automation/rules/0/steps/0/amount', 'lots', true);
    await root.buttons('Go to the step')[0].click();
    expect(root.querySelector('.ee-tab.active')!.dataset.tab).toBe('automation');
    const step = root.all().find(node => node.dataset.pointer === '/automation/rules/0/steps/0')!;
    expect(step.classList.contains('open')).toBe(true);
    // Technical messages and the JSON tab only in expert view.
    expect(root.text()).not.toContain('Technical:');
    editor.setExpert(true);
    expect(root.text()).toContain('Technical:');
    await root.buttons().find(button => button.dataset.tab === 'json')!.click();
    const area = byFocus(root, 'json#text');
    area.value = '{ "id": "test-card", "name": "" ';
    await root.buttons('Apply')[0].click();
    expect(root.text()).toContain('This is not valid JSON');
    area.value = JSON.stringify({ ...entry(), id: 'another' });
    await root.buttons('Apply')[0].click();
    expect(root.text()).toContain('The id must stay');
    area.value = JSON.stringify({ ...entry(), level: 2 });
    await root.buttons('Apply')[0].click();
    expect(editor.current?.entry.level).toBe(2);
  });

  it('edits a number source and a condition with plain controls', async () => {
    const { editor, root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click();
    await root.buttons().find(button => button.ariaLabel === 'Edit: Step 1, Spend')!.click();
    const source = byFocus(root, '/automation/rules/0/steps/0/amount#source');
    source.value = 'based';
    await source.dispatch('change');
    expect(editor.current!.get('/automation/rules/0/steps/0/amount')).toEqual({ expr: 'actor.level' });
    const times = byFocus(root, '/automation/rules/0/steps/0/amount#times');
    await type(times, '2');
    expect(editor.current!.get('/automation/rules/0/steps/0/amount')).toEqual({ expr: 'actor.level * 2' });
    // "+ Add a condition": a roll-free action offers facts about the character.
    const add = byFocus(root, '/automation/rules/0/condition#add');
    const option = add.all().find(node => node.tag === 'option' && node.text() === 'Your tier is at least 1')!;
    add.value = option.value;
    await add.dispatch('change');
    expect(editor.current!.get('/automation/rules/0/condition')).toEqual({ expr: 'actor.tier >= 1' });
    const value = byFocus(root, '/automation/rules/0/condition#row0#value');
    await type(value, '3');
    expect(editor.current!.get('/automation/rules/0/condition')).toEqual({ expr: 'actor.tier >= 3' });
    expect(root.text()).toContain('No problems found');
    await root.buttons('Remove')[0].click();
    expect(editor.current!.get('/automation/rules/0/condition')).toBeUndefined();
  });

  it('keeps a formula no pattern matches as a custom chip, untouched', async () => {
    const custom = { ...entry() };
    custom.automation.rules[0].steps[0] = { type: 'spend', resource: { track: 'hope' }, amount: { expr: 'max(1, floor(actor.level / 3) + 1)' } } as never;
    const mock = host({ 'GET /api/dm/catalog/domain-cards/entries/test-card': () => ({ status: 200, body: { id: 'test-card', revision: 'r', entry: custom } }) });
    const editor = new EntryEditor(mock.http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    await editor.openEntry('domain-cards', 'test-card');
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click();
    await root.buttons().find(button => button.ariaLabel === 'Edit: Step 1, Spend')!.click();
    expect(root.text()).toContain('Custom formula');
    expect(root.text()).not.toContain('floor(');
    expect(editor.current!.dirty()).toBe(false);
  });

  it('adds a behaviour and a step through the picker', async () => {
    const { editor, root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click();
    await root.buttons('A bonus that is always on')[0].click();
    const rules = editor.current!.get('/automation/rules') as unknown[];
    expect(rules).toHaveLength(2);
    expect(root.text()).toContain('This behaviour has no steps yet');
    const add = byFocus(root, '/automation/rules/1/steps#add');
    await add.click();
    const dialog = openDialog(dom.body as unknown as FakeElement)!;
    const card = dialog.querySelectorAll('button.ee-picker-card').find(node => node.dataset.step === 'modify')!;
    await card.click();
    await dialog.buttons('Add this step')[0].click();
    expect(editor.current!.get('/automation/rules/1/steps/0')).toEqual({ type: 'modify', stat: 'evasion', value: 1 });
    expect(root.text()).toContain('No problems found');
  });
});
