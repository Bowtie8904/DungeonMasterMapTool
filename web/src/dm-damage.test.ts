import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, FakeElement } from './test-support/fake-dom';
import { DmDamagePage } from './dm-damage';
import { parseApplyDamageRequest, type ApplyDamageRequest } from './dm-apply-damage';
import type { SocketLike } from './dm-chat';
import { sharedText } from './daggerheart/text-catalog';

class FakeSocket implements SocketLike {
  readyState = 0;
  sent: Array<Record<string, unknown>> = [];
  closed = false;
  onopen: ((event: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onclose: ((event: { code: number; reason?: string }) => void) | null = null;
  constructor(readonly url: string) {}
  send(data: string): void { this.sent.push(JSON.parse(data)); }
  close(): void { this.closed = true; this.readyState = 3; }
  open(): void { this.readyState = 1; this.onopen?.({}); }
  receive(message: Record<string, unknown>): void { this.onmessage?.({ data: JSON.stringify(message) }); }
}

const request: ApplyDamageRequest = { id: 1, ts: 1000, actorId: 'hero', roller: 'Kael', title: 'Longsword damage', damage: 14, type: 'physical' };
const targets = [
  { tokenId: 't1', name: 'Skeleton Warrior', color: { key: 'red', name: 'Red', hex: '#e6194b' }, markedHp: 2, maxHp: 6, markedStress: 2, maxStress: 3, dead: false,
    hidden: false, thresholds: '7/13', features: [], distance: 1, range: 'Melee' },
  { tokenId: 't2', name: 'Bone Golem', color: { key: 'green', name: 'Green', hex: '#3cb44b' }, markedHp: 0, maxHp: 8, dead: false,
    hidden: true, thresholds: '10/20', features: [{ name: 'Only Bones', classification: 'Passive', description: 'The Golem is resistant to physical damage.' }] },
  { tokenId: 't3', name: 'Cultist', color: { key: 'purple', name: 'Purple', hex: '#9b4dff' }, markedHp: 4, maxHp: 4, dead: true,
    hidden: false, thresholds: '8/15', features: [] },
];

let body: FakeElement;
let socket: FakeSocket;
let done: number;

function start(roll: ApplyDamageRequest | null = request): DmDamagePage {
  const page = new DmDamagePage('grant', roll, url => (socket = new FakeSocket(url)), () => ({ done: () => { done++; } }));
  body.append(page.element as unknown as FakeElement);
  page.start();
  return page;
}

beforeEach(() => {
  body = installFakeDom().body;
  done = 0;
  vi.stubGlobal('location', { protocol: 'http:', host: '127.0.0.1:7080', hash: '', pathname: '/', search: '?dm-damage=1' });
});
afterEach(() => vi.unstubAllGlobals());

describe('Apply damage window', () => {
  it('reads its roll from the window query', () => {
    expect(parseApplyDamageRequest(JSON.stringify(request))).toEqual(request);
    expect(parseApplyDamageRequest(JSON.stringify({ ...request, type: 'other', actorId: 5 }))).toEqual(
      { id: 1, ts: 1000, roller: 'Kael', title: 'Longsword damage', damage: 14, type: 'physical' });
    expect(parseApplyDamageRequest(JSON.stringify({ ...request, selected: ['t2', 7] }))?.selected).toEqual(['t2']);
    expect(parseApplyDamageRequest('{"id":1}')).toBeNull();
    // The party strip's Apply damage: no roll card.
    expect(parseApplyDamageRequest('{"roller":"DM","title":"No damage roll","damage":0,"type":"physical","selected":["t1"]}'))
      .toEqual({ roller: 'DM', title: 'No damage roll', damage: 0, type: 'physical', selected: ['t1'] });
    expect(parseApplyDamageRequest('{"id":1,"damage":0}')).toBeNull();
    expect(parseApplyDamageRequest(null)).toBeNull();
  });

  it('asks for the targets over the DM chat socket, applies the picked hits and closes the window', async () => {
    start();
    expect(socket.url).toBe('ws://127.0.0.1:7080/ws?dm-chat=grant');
    socket.open();
    const ask = socket.sent.at(-1)!;
    expect(ask).toMatchObject({ type: 'dmDamageTargets', actorId: 'hero' });
    socket.receive({ type: 'dmDamageTargets', reqId: ask.reqId, fromToken: true, targets });
    socket.receive({ type: 'dmResult', reqId: ask.reqId, command: 'dmDamageTargets', ok: true });
    await settle();

    const rows = () => body.querySelectorAll('.apply-damage-target');
    expect(rows().map(row => row.querySelector('.apply-damage-name b')!.text())).toEqual(['Skeleton Warrior', 'Bone Golem']);
    expect(rows()[0].querySelector('.apply-damage-color')!.text()).toBe('Red');
    expect(body.querySelector('.apply-damage-defeated')!.text()).toBe('Defeated: Purple Cultist');
    expect(body.querySelector('.apply-damage-caption')!.text()).toContain('nearest to Kael first');
    const apply = () => body.querySelector('.apply-damage-actions button.primary')!;
    expect(apply().disabled).toBe(true);

    await rows()[0].click();
    await rows()[1].click();
    expect(body.querySelector('.apply-damage-source')!.text()).toBe('from Only Bones');
    expect(apply().text()).toBe('Apply to 2 adversaries');
    await apply().click();
    const sent = socket.sent.at(-1)!;
    expect(sent).toMatchObject({ type: 'dmApplyDamage', id: 1, ts: 1000, hits: [
      { tokenId: 't1', hp: 3, label: `${sharedText('damage.severity.severe')} · 3 HP` },
      { tokenId: 't2', hp: 1, label: `${sharedText('damage.severity.minor')} · 1 HP` }] });

    // A refusal keeps the window open with the error; success closes it.
    socket.receive({ type: 'dmResult', reqId: sent.reqId, command: 'dmApplyDamage', ok: false, error: 'That adversary is no longer on the open map.' });
    await settle();
    expect(body.querySelector('.apply-damage-status')!.text()).toBe('That adversary is no longer on the open map.');
    expect(done).toBe(0);
    await apply().click();
    socket.receive({ type: 'dmResult', reqId: socket.sent.at(-1)!.reqId, command: 'dmApplyDamage', ok: true });
    await settle();
    expect(done).toBe(1);
    expect(socket.closed).toBe(true);
  });

  it('lets the DM set the HP and the Stress per adversary; Stress past the free Stress marks 1 HP', async () => {
    start({ ...request, selected: ['t1'] });
    socket.open();
    const ask = socket.sent.at(-1)!;
    socket.receive({ type: 'dmDamageTargets', reqId: ask.reqId, fromToken: true, targets });
    socket.receive({ type: 'dmResult', reqId: ask.reqId, command: 'dmDamageTargets', ok: true });
    await settle();
    const row = () => body.querySelectorAll('.apply-damage-target')[0];
    const stepperOf = (key: string) => row().querySelector(`.apply-damage-mark.${key}`)!;
    const value = (key: string) => (stepperOf(key).querySelector('input') as unknown as { value: string }).value;
    const press = async (key: string, index: number) => { await stepperOf(key).querySelectorAll('button')[index].click(); await settle(); };
    expect(value('hp')).toBe('3');
    expect(value('stress')).toBe('0');
    expect(row().querySelector('.apply-damage-severity')!.text()).toBe(`${sharedText('damage.severity.severe')} · 3 HP`);
    await press('hp', 1);
    expect(value('hp')).toBe('4');
    expect(row().classList.contains('on'), 'a stepper click keeps the row selected').toBe(true);
    expect(row().querySelector('.apply-damage-severity')!.text()).toContain(', defeated');
    await press('hp', 0);
    await press('stress', 1);
    await press('stress', 1);
    expect(row().querySelector('.apply-damage-overflow')!.text()).toBe('1 Stress free, +1 HP instead');
    expect(row().querySelector('.apply-damage-meta')!.text()).toContain('Stress 3/3');
    expect(stepperOf('stress').querySelectorAll('button')[1].disabled, 'one past the free Stress is the last step').toBe(true);
    await body.querySelector('.apply-damage-actions button.primary')!.click();
    expect(socket.sent.at(-1)).toMatchObject({ type: 'dmApplyDamage', hits: [{ tokenId: 't1', hp: 3, baseHp: 3, stress: 2 }] });
  });

  it('reaches the Stress overflow on an adversary with no Stress marked yet', async () => {
    start({ ...request, selected: ['t1'] });
    socket.open();
    const ask = socket.sent.at(-1)!;
    socket.receive({ type: 'dmDamageTargets', reqId: ask.reqId, targets: [{ ...targets[0], markedStress: 0, maxStress: 3 }] });
    socket.receive({ type: 'dmResult', reqId: ask.reqId, command: 'dmDamageTargets', ok: true });
    await settle();
    const stress = () => body.querySelector('.apply-damage-mark.stress')!;
    for (let i = 0; i < 4; i++) { await stress().querySelectorAll('button')[1].click(); await settle(); }
    expect((stress().querySelector('input') as unknown as { value: string }).value).toBe('4');
    expect(body.querySelector('.apply-damage-overflow')!.text()).toBe('3 Stress free, +1 HP instead');
    expect(stress().querySelectorAll('button')[1].disabled).toBe(true);
  });

  it('preselects the adversaries selected on the DM map that can take damage', async () => {
    start({ ...request, selected: ['t2', 't3', 'hero-token'] });
    socket.open();
    const ask = socket.sent.at(-1)!;
    socket.receive({ type: 'dmDamageTargets', reqId: ask.reqId, fromToken: true, targets });
    socket.receive({ type: 'dmResult', reqId: ask.reqId, command: 'dmDamageTargets', ok: true });
    await settle();
    const rows = body.querySelectorAll('.apply-damage-target');
    expect(rows.map(row => row.classList.contains('on'))).toEqual([false, true]);
    const apply = body.querySelector('.apply-damage-actions button.primary')!;
    expect(apply.disabled).toBe(false);
    await apply.click();
    expect(socket.sent.at(-1)).toMatchObject({ type: 'dmApplyDamage', hits: [{ tokenId: 't2', hp: 1 }] });
  });

  it('cancels by closing the window and closes when hosting stops', async () => {
    start();
    socket.open();
    const ask = socket.sent.at(-1)!;
    socket.receive({ type: 'dmDamageTargets', reqId: ask.reqId, targets: [] });
    socket.receive({ type: 'dmResult', reqId: ask.reqId, command: 'dmDamageTargets', ok: true });
    await settle();
    expect(body.querySelector('.apply-damage-targets .hint')!.text()).toBe('No adversary on your map can take damage.');
    expect(body.querySelector('.apply-damage-caption')!.text()).toContain('in map order');
    await body.querySelector('.apply-damage-actions')!.querySelectorAll('button')[0].click();
    expect(done).toBe(1);

    start();
    socket.open();
    socket.receive({ type: 'kicked', reason: 'Session ended' });
    expect(done).toBe(2);
  });

  it('explains a window without its roll or a failed target request', async () => {
    start(null);
    expect(body.querySelector('.apply-damage-state')!.text()).toContain('lost its roll');
    body.replaceChildren();
    start();
    socket.open();
    socket.receive({ type: 'dmResult', reqId: socket.sent.at(-1)!.reqId, command: 'dmDamageTargets', ok: false, error: 'The DM app did not answer. Try again.' });
    await settle();
    expect(body.querySelector('.apply-damage-state')!.text()).toBe('The DM app did not answer. Try again.');
  });
});
