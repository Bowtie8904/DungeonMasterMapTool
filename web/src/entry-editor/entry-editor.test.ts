// The editor screens with a mocked host: loading, editing, Save (PUT with the revision), the 409 conflict and its reload,
// the host's 400 diagnostics, Save as new (unique name, POST), the checks' "Go to the step" and the expert JSON view.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, settle, type FakeDom, type FakeElement } from '../test-support/fake-dom';
import { STEPS } from './descriptors';
import { EntryEditor, exampleWords } from './entry-editor';
import { EntryModel } from './model';
import { testEntry } from '../test-support/test-catalogs';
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
function host(answers: Partial<Record<string, (body: unknown, self: Host) => HttpResult | Promise<HttpResult>>> = {}) {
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
/** Opens every behaviour card (they start collapsed, showing their plain-words summary). */
async function openBehaviours(root: FakeElement): Promise<void> {
  for (let toggle = root.buttons().find(b => b.ariaLabel?.startsWith('Show the settings')); toggle; toggle = root.buttons().find(b => b.ariaLabel?.startsWith('Show the settings')))
    await toggle.click();
}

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

  it('starts each behaviour collapsed with its plain-words summary, and opens it with the toggle', async () => {
    const { root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click();
    const card = () => root.querySelector('article.ee-rule')!;
    expect(card().classList.contains('collapsed')).toBe(true);
    expect(card().querySelectorAll('.ee-plain-line').length).toBeGreaterThan(0);
    expect(card().text()).not.toContain('WHEN');
    expect(root.buttons().some(button => button.ariaLabel === 'Edit: Step 1, Spend')).toBe(false);
    const toggle = root.buttons().find(button => button.ariaLabel?.startsWith('Show the settings'))!;
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    await toggle.click();
    expect(card().classList.contains('collapsed')).toBe(false);
    expect(card().text()).toContain('WHEN');
    expect(root.buttons().some(button => button.ariaLabel === 'Edit: Step 1, Spend')).toBe(true);
    await root.buttons().find(button => button.ariaLabel?.startsWith('Hide the settings'))!.click();
    expect(card().classList.contains('collapsed')).toBe(true);
  });

  it('adds a usage limit as its own kind of behaviour: once per long rest, opened, valid', async () => {
    const { editor, root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click();
    const add = () => root.buttons().find(button => button.ariaLabel?.startsWith('Add a behaviour: Limited uses.'))!;
    await add().click();
    const rules = editor.current!.get('/automation/rules') as Array<{ trigger: { type: string }; steps: Array<Record<string, unknown>> }>;
    const limit = rules[rules.length - 1];
    expect(limit.trigger.type).toBe('passive');
    expect(limit.steps).toEqual([{ type: 'counter', id: 'uses', max: 1, per: 'longRest' }]);
    expect(editor.currentChecks.filter(check => check.severity === 'error')).toEqual([]);
    expect(root.querySelectorAll('article.ee-rule')[rules.length - 1].classList.contains('collapsed')).toBe(false);
    await add().click();
    const second = (editor.current!.get('/automation/rules') as typeof rules).at(-1)!;
    expect(second.steps[0].id).not.toBe('uses');
    expect(editor.currentChecks.filter(check => check.severity === 'error')).toEqual([]);
  });

  it('edits a number source and a condition with plain controls', async () => {
    const { editor, root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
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
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
    await root.buttons().find(button => button.ariaLabel === 'Edit: Step 1, Spend')!.click();
    expect(root.text()).toContain('Custom formula');
    expect(root.text()).not.toContain('floor(');
    expect(editor.current!.dirty()).toBe(false);
  });

  it('shows, hides and words the chat report in its own section', async () => {
    const { editor, root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
    const section = () => root.querySelector('.ee-chat-report')!;
    expect(section().text()).toContain('CHAT REPORT');
    expect(byFocus(root, '/automation/rules/0/texts/reportTitle')).toBeTruthy();
    const pick = () => byFocus(root, '/automation/rules/0#report');
    expect(pick().value).toBe('auto');
    expect(root.text()).toContain('Chat report: posts “Test Card” to the chat, listing what it did.');
    pick().value = 'off';
    await pick().dispatch('change');
    expect(editor.current!.get('/automation/rules/0/presentation')).toEqual({ noReport: true });
    expect(root.text()).toContain('Chat report: none');
    expect(root.all().some(node => node.dataset.focus === '/automation/rules/0/texts/reportTitle')).toBe(false);
    pick().value = 'explicit';
    await pick().dispatch('change');
    expect(editor.current!.get('/automation/rules/0/presentation')).toEqual({ explicitReport: true });
    pick().value = 'auto';
    await pick().dispatch('change');
    expect(editor.current!.get('/automation/rules/0/presentation')).toBeUndefined();
    expect(editor.current!.entry).toEqual(entry());
    // Switched on without a title, it gets the usual one.
    editor.current!.set('/automation/rules/0/presentation', { noReport: true }, true);
    editor.current!.set('/automation/rules/0/texts/reportTitle', undefined, true);
    pick().value = 'auto';
    await pick().dispatch('change');
    expect(editor.current!.get('/automation/rules/0/texts/reportTitle')).toEqual(expect.any(String));
    expect(editor.currentChecks.filter(check => check.severity === 'error')).toEqual([]);
  });

  it('adds a behaviour and a step through the picker', async () => {
    const { editor, root } = await opened();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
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

/** A host answer that waits until the test lets it go. */
function deferred(result: HttpResult) {
  let release!: () => void;
  const gate = new Promise<void>(resolve => { release = resolve; });
  return { answer: async () => { await gate; return result; }, release };
}

describe('entry editor screens: review fixes', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  async function opened(answers?: Parameters<typeof host>[0]) {
    const mock = host(answers);
    const editor = new EntryEditor(mock.http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    await editor.openEntry('domain-cards', 'test-card');
    return { ...mock, editor, root };
  }

  it('keeps edits typed while a save is on its way unsaved', async () => {
    const put = deferred({ status: 200, body: { id: 'test-card', revision: 'rev-2', file: 'domain-cards/test-card.json' } });
    const { editor, root } = await opened({ 'PUT /api/dm/catalog/domain-cards/entries/test-card': put.answer });
    await type(byFocus(root, '/name'), 'Bone Card');
    await root.buttons('Save')[0].click();
    await type(byFocus(root, '/text'), 'Typed while saving.');
    put.release();
    await settle();
    expect(editor.current!.revision).toBe('rev-2');
    expect(editor.current!.original).toEqual({ ...entry(), name: 'Bone Card' });
    expect(editor.current!.dirty()).toBe(true);
    expect(root.querySelector('.ee-badge')!.hidden).toBe(false);
  });

  it('ignores the answer to a save of an entry the GM has left meanwhile', async () => {
    const put = deferred({ status: 400, body: { error: 'Invalid', diagnostics: [{ path: '/automation/rules/0/steps/0/amount', message: 'Expected a number' }] } });
    const { editor, root } = await opened({ 'PUT /api/dm/catalog/domain-cards/entries/test-card': put.answer });
    await type(byFocus(root, '/text'), 'Mine.');
    await root.buttons('Save')[0].click();
    editor.useModel(new EntryModel('domain-cards', 'other', 'r', { id: 'other', name: 'Other Card' }));
    put.release();
    await settle();
    expect(editor.current!.id).toBe('other');
    expect(editor.currentChecks).toEqual([]);
    expect(root.text()).not.toContain('The host refused to save');
  });

  it('keeps JSON typed in expert view as unsaved work until it is applied or reset', async () => {
    const { editor, root } = await opened();
    editor.setExpert(true);
    await root.buttons().find(button => button.dataset.tab === 'json')!.click();
    await type(byFocus(root, 'json#text'), '{ "id": "test-card", "name": "Draft" }');
    expect(editor.unsaved()).toBe(true);
    expect(root.querySelector('.ee-badge')!.hidden).toBe(false);
    // A redraw, another tab and even leaving expert view keep it.
    editor.setExpert(false);
    await root.buttons().find(button => button.dataset.tab === 'basics')!.click();
    await root.buttons().find(button => button.dataset.tab === 'json')!.click();
    expect(byFocus(root, 'json#text').value).toBe('{ "id": "test-card", "name": "Draft" }');
    // Save refuses while the draft is not applied, and leaving asks first.
    await type(byFocus(root, '/name') ?? byFocus(root, 'json#text'), byFocus(root, 'json#text').value);
    expect(root.buttons('Save')[0].disabled).toBe(true);
    expect(root.text()).toContain('Apply or reset the JSON you typed first.');
    const leaving = editor.mayLeave();
    const dialog = openDialog(dom.body as unknown as FakeElement, 'Leave this entry?')!;
    await dialog.buttons('Stay')[0].click();
    expect(await leaving).toBe(false);
    await root.buttons('Reset to the current entry')[0].click();
    expect(editor.unsaved()).toBe(false);
  });

  it('moves between tabs with the arrow keys, also when the WebView leaves the key name empty', async () => {
    const { root } = await opened();
    const tab = root.buttons().find(button => button.dataset.tab === 'basics')!;
    for (const handler of tab.listeners.get('keydown') ?? []) await handler({ key: '', keyCode: 39 } as never);
    expect(root.querySelector('.ee-tab.active')!.dataset.tab).toBe('automation');
  });

  it('keeps a step open when it moves, and a condition value keeps its field while typing', async () => {
    const { editor, root } = await opened();
    editor.current!.insert('/automation/rules/0/steps', { type: 'report', text: 'Done.' });
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
    await root.buttons().find(button => button.ariaLabel === 'Edit: Step 1, Spend')!.click();
    await root.buttons().find(button => button.ariaLabel === 'Move down: Step 1, Spend')!.click();
    const moved = root.all().find(node => node.dataset.pointer === '/automation/rules/0/steps/1')!;
    expect(moved.classList.contains('open')).toBe(true);
    expect(root.all().find(node => node.dataset.pointer === '/automation/rules/0/steps/0')!.classList.contains('open')).toBe(false);
    const add = byFocus(root, '/automation/rules/0/condition#add');
    add.value = add.all().find(node => node.tag === 'option' && node.text() === 'Your tier is at least 1')!.value;
    await add.dispatch('change');
    const value = byFocus(root, '/automation/rules/0/condition#row0#value');
    await type(value, '2');
    await type(value, '3');
    expect(root.contains(value)).toBe(true);
    expect(editor.current!.get('/automation/rules/0/condition')).toEqual({ expr: 'actor.tier >= 3' });
  });

  it('shows the value of the option picked as plain rows (a damage bonus by the trait picked)', async () => {
    // A roll option that adds the trait the player picks: the formula reads the option picked, with a fallback.
    const picked = { ...entry(), automation: { rules: [{ id: 'option-finesse', label: 'Test Picked Trait', trigger: { type: 'roll', phase: 'before',
      on: 'damage', activation: 'optional' }, texts: { option: 'Add your Finesse or Agility to damage', applied: 'Test Picked Trait' }, steps: [
      { type: 'choose', prompt: 'Damage bonus trait', as: 'trait', min: 1, max: 1, options: [{ id: 'Finesse', label: 'Finesse' }, { id: 'Agility', label: 'Agility' }] },
      { type: 'rollModifier', value: { expr: 'coalesce(first(results.trait), "Finesse") == "Finesse" ? actor.stats.traits.Finesse : (actor.stats.traits.Agility)' } }] }] } };
    const { editor, root } = await opened({
      'GET /api/dm/catalog/domain-cards/entries/test-card': () => ({ status: 200, body: { id: 'test-card', revision: 'r', entry: picked } }),
    });
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
    expect(root.text()).toContain('Add your Finesse if “Finesse” is picked, otherwise your Agility to the roll.');
    await root.buttons().find(button => button.ariaLabel === 'Edit: Step 2, Add to the roll')!.click();
    expect(byFocus(root, '/automation/rules/0/steps/1/value#source').value).toBe('based');
    expect(root.text()).toContain('The option picked (Finesse, Agility)');
    expect(root.text()).toContain('If “Finesse” is picked');
    const otherwise = byFocus(root, '/automation/rules/0/steps/1/value#otherwise');
    otherwise.value = 'fixed';
    await otherwise.dispatch('change');
    expect(editor.current!.get('/automation/rules/0/steps/1/value')).toEqual({ expr: 'coalesce(first(results.trait), "Finesse") == "Finesse" ? actor.stats.traits.Finesse : (1)' });
  });

  it('shows what the picker\'s catalog example does', async () => {
    // The picker loads the example entry descriptors.ts names; the host answers with a test entry that uses the step.
    const { category, entry: id } = STEPS.rollModifier.example!;
    const example = { ...testEntry<Record<string, unknown>>('domain-cards', 'test-step-zoo-card'), id };
    const { root } = await opened({
      [`GET /api/dm/catalog/${category}/entries/${id}`]: () => ({ status: 200, body: { id, revision: 'r', entry: example } }),
    });
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click(); await openBehaviours(root);
    await byFocus(root, '/automation/rules/0/steps#add').click();
    const dialog = openDialog(dom.body as unknown as FakeElement)!;
    await dialog.querySelectorAll('button.ee-picker-card').find(node => node.dataset.step === 'rollModifier')!.click();
    await settle();
    expect(dialog.querySelector('.ee-example')!.text()).toMatch(/^Example from the catalog: Test Step Zoo Card: Add .+ to the roll(, then .+)?\.$/);
  });

  it('words a step example as one sentence with the step next to it', () => {
    const whisper = { id: 'test-whisper-card', name: 'Test Whisper Card', automation: { rules: [{ id: 'action-use', label: 'Test Whisper Card',
      trigger: { type: 'action' }, steps: [{ type: 'spend', resource: { track: 'stress' }, amount: 1 },
        { type: 'requestRoll', action: 'use', trait: 'spellcast', as: 'actionRoll' }] }] } };
    expect(exampleWords(whisper, 'spend')).toBe('Test Whisper Card: Spend 1 Stress, then ask for a roll with the Spellcast trait.');
    expect(exampleWords(whisper, 'branch')).toBeFalsy();
  });
});
