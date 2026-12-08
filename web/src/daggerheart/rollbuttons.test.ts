import { afterEach, describe, expect, it, vi } from 'vitest';
// Chat roll buttons: the automation chat actions and the core reward, death-move, damage and reroll buttons.
import { rerollRequestFor, rollButtons, rollContext, type RollButtonHost } from './rollbuttons';
import { emptyCharacter, type CharacterSheet } from './data';
import type { ChatMessage, RollMessage } from '../protocol';
import { SheetBus } from './view';
import { sharedText } from './text-catalog';
import { undyingTexts } from './death';

class FakeElement {
  className = '';
  hidden = false;
  disabled = false;
  title = '';
  textContent = '';
  id = '';
  tabIndex = -1;
  style: Record<string, string> = {};
  attrs = new Map<string, string>();
  classList = {
    add: (value: string) => { this.className += ` ${value}`; },
    remove: (value: string) => { this.className = this.className.split(' ').filter(name => name !== value).join(' '); },
  };
  value = '';
  max = '';
  setAttribute(key: string, value: string): void { this.attrs.set(key, value); }
  removeAttribute(key: string): void { this.attrs.delete(key); }
  getAttribute(key: string): string | null { return this.attrs.get(key) ?? null; }
  open = false;
  removed = false;
  get valueAsNumber(): number { return this.value === '' ? NaN : Number(this.value); }
  showModal(): void { this.open = true; }
  close(): void {
    this.open = false;
    for (const callback of this.listeners.get('close') ?? []) void callback();
  }
  remove(): void { this.removed = true; }
  focus(): void {}
  select(): void {}
  children: FakeElement[] = [];
  listeners = new Map<string, Array<() => unknown>>();
  constructor(readonly tagName: string) {}
  append(...nodes: Array<FakeElement | string>): void {
    for (const node of nodes) {
      if (typeof node === 'string') {
        const text = new FakeElement('#text');
        text.textContent = node;
        this.children.push(text);
      } else this.children.push(node);
    }
  }
  replaceChildren(...nodes: FakeElement[]): void { this.children = nodes; }
  addEventListener(type: string, callback: () => unknown): void {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), callback]);
  }
  async click(): Promise<void> {
    for (const callback of this.listeners.get('click') ?? []) await callback();
  }
  queryAll(tag: string): FakeElement[] {
    return [...(this.tagName === tag ? [this] : []), ...this.children.flatMap((child) => child.queryAll(tag))];
  }
  get text(): string { return this.textContent + this.children.map((child) => child.text).join(''); }
}

function character(name: string, feature: { name: string; automation: object } | undefined): CharacterSheet {
  return {
    ...emptyCharacter(name),
    name,
    activeWeapons: [],
    features: feature ? [feature] : [],
    heritage: [],
    loadout: [],
    vault: [],
    inventory: [],
    effects: [],
    usage: {},
    resources: {},
    hp: { on: 0, slots: 6, total: 6 },
    hope: { on: 2, slots: 6, total: 6 },
    stress: { on: 2, slots: 6, total: 6 },
  } as unknown as CharacterSheet;
}

function hostFor(sheets: Record<string, CharacterSheet>): { sent: unknown[]; logged: string[]; host: RollButtonHost } {
  const sent: unknown[] = [];
  const logged: string[] = [];
  return {
    sent,
    logged,
    host: {
      actorIds: () => Object.keys(sheets),
      sheet: async (id: string) => {
        const character = sheets[id];
        return character ? {
          character,
          bus: new SheetBus(),
          save: Object.assign(() => undefined, { flush: async () => undefined }),
        } : undefined;
      },
      targetActors: () => [],
      send: (roll: unknown) => { sent.push(roll); return true; },
      log: (text: string) => logged.push(text),
      toast: vi.fn(),
    },
  };
}

const original: RollMessage = {
  id: 21,
  ts: 1000,
  fromId: 'player-b',
  from: 'Bob',
  kind: 'duality',
  label: 'Agility action',
  expression: '2d12+2',
  rolls: [3, 9],
  total: 14,
  actorId: 'actor-b',
  source: 'action',
  breakdown: [
    { label: 'Hope', expression: '1d12', rolls: [3], total: 3 },
    { label: 'Fear', expression: '1d12', rolls: [9], total: 9 },
    { label: 'Modifier', expression: '+2', rolls: [], total: 2 },
  ],
};

afterEach(() => vi.unstubAllGlobals());

describe('automation v2 chat-card triggers', () => {
  it('asks every sheet the client controls for v2 after-roll controls and places them in their section', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const bus = new SheetBus();
    const control = new FakeElement('span');
    const rollActions = vi.fn(async () => [{ section: 'feature' as const, element: control as unknown as HTMLElement }]);
    bus.rollActions = rollActions;
    const { host } = hostFor({ 'actor-b': c });
    host.sheet = async (id: string) => id === 'actor-b'
      ? { character: c, bus, save: Object.assign(() => undefined, { flush: async () => undefined }) } : undefined;

    const own = rollButtons(original, { ...host, playerId: 'player-b' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    // The viewing player decides the otherPlayer audience.
    expect(rollActions).toHaveBeenCalledWith(original, 'player-b');
    const group = own.queryAll('div').find(node => node.className === 'roll-action-group feature')!;
    expect(group.children).toContain(control);
    expect(own.hidden).toBe(false);

    // Another player's client asks its own sheets too: their ally and any rules react to this roll; the sheet selects
    // its rules by audience, so a sheet without such rules returns none.
    rollActions.mockClear();
    rollActions.mockResolvedValueOnce([]);
    const other = rollButtons(original, { ...host, playerId: 'player-a' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(rollActions).toHaveBeenCalledWith(original, 'player-a');
    expect(other.queryAll('span')).not.toContain(control);
    // A client without sheets asks nothing.
    rollActions.mockClear();
    rollButtons(original, { ...host, playerId: 'player-c', actorIds: () => [], sheet: async () => undefined });
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(rollActions).not.toHaveBeenCalled();
  });
});

describe('cross-player roll buttons', () => {
  it('offers a v2 sheet\'s allyDamage actions on allied incoming-damage reports, disabled by their blocker', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Caster', undefined);
    const run = vi.fn(async () => '');
    const reactions = vi.fn(async () => [{ key: 'card-1/action-reaction', text: 'Hideous Retribution reaction', run },
      { key: 'card-2/action-react', text: 'Other reaction', blocker: 'No Spellcast trait is available', run }]);
    const { host } = hostFor({});
    const supported = { ...host, actorIds: () => ['caster'], sheet: async () => ({
      character: c, bus: { allyDamageReactions: reactions } as unknown as SheetBus, save: () => {},
    }) };
    const message: ChatMessage = { id: 1, ts: 1, fromId: 'ally-player', from: 'Ally', actorId: 'ally', text: 'Damage taken.', incomingDamage: true };
    const ally = rollButtons(message, supported) as unknown as FakeElement;
    const own = rollButtons({ ...message, actorId: 'caster' }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const [first, second] = ally.queryAll('button');
    expect([first.text, second.text]).toEqual(['Hideous Retribution reaction', 'Other reaction']);
    expect([first.disabled, second.disabled]).toEqual([false, true]);
    expect(second.title).toBe('No Spellcast trait is available');
    expect(first.title).toBe(sharedText('rollButtons.allyReactionHint'));
    expect(own.queryAll('button')).toHaveLength(0);
    await first.click();
    expect(run).toHaveBeenCalledOnce();
    // Once per damage report: the button is disabled, a second click does nothing, and a repaint keeps it disabled.
    expect(first.disabled).toBe(true);
    await first.click();
    expect(run).toHaveBeenCalledOnce();
    const again = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(again.queryAll('button')[0].disabled).toBe(true);
    // Another damage report offers it again.
    const next = rollButtons({ ...message, id: 2, ts: 2 }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(next.queryAll('button')[0].disabled).toBe(false);
  });

  it('carries the linked-damage source snapshot to damage and resolves it from the card without one', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Fighter', undefined);
    c.loadout = [{ name: 'Rage Up', domain: 'Blade', level: 6, type: 'Ability', recall: 1, text: 'Current rules' }];
    const damage = vi.fn((..._args: unknown[]) => true);
    const { host } = hostFor({ 'actor-b': c });
    const supported = { ...host, playerId: original.fromId,
      sheet: async () => ({ character: c, bus: { damage } as unknown as SheetBus, save: Object.assign(() => undefined, { flush: async () => undefined }) }) };
    const source = { name: 'Rage Up', text: 'Original rules', source: 'Copycat - Blade - Level 6 Ability' };
    const attack = { ...original, source: 'action,attack,option:card:Copycat/Rage Up:rage1,linkedDamage:12,linkedDamageSource:card:Copycat/Rage Up', weapon: 'Dagger',
      breakdown: [{ label: 'Rage Up', expression: '0', total: 0, rolls: [], rollSource: source }] };
    const snapshot = rollButtons(attack, supported) as unknown as FakeElement;
    const legacy = rollButtons({ ...attack, source: 'action,attack,linkedDamage:6,linkedDamageSource:card:Rage Up', breakdown: undefined }, supported) as unknown as FakeElement;
    const ordinary = rollButtons({ ...attack, source: 'action,attack', breakdown: undefined }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await snapshot.queryAll('button').find(button => button.text === sharedText('rollButtons.damage'))!.click();
    expect(damage.mock.calls[0][4]).toBe(12);
    expect(damage.mock.calls[0][8]).toEqual(source);
    await legacy.queryAll('button').find(button => button.text === sharedText('rollButtons.damage'))!.click();
    expect(damage.mock.calls[1][8]).toEqual({ name: 'Rage Up', text: 'Current rules', source: 'Blade - Level 6 Ability' });
    await ordinary.queryAll('button').find(button => button.text === sharedText('rollButtons.damage'))!.click();
    expect(damage.mock.calls[2][4]).toBeUndefined();
    expect(damage.mock.calls[2][8]).toBeUndefined();

    const rage = c.loadout[0];
    c.loadout = [{ name: 'Copycat', domain: 'Midnight', level: 8, type: 'Ability', recall: 1, text: '',
      borrowedCard: { sourceActorId: 'other', sourceActorName: 'Other', card: rage } }];
    const copied = rollButtons({ ...attack, breakdown: undefined }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await copied.queryAll('button').find(button => button.text === sharedText('rollButtons.damage'))!.click();
    expect(damage.mock.calls[3][8]).toEqual({ name: 'Rage Up', text: 'Current rules', source: 'Copycat - Blade - Level 6 Ability' });
  });

  it('carries Honed Proficiency from only the clicked attack into damage', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const damage = vi.fn(() => true);
    const box = rollButtons({ ...original, source: 'attack,action,proficiency:1', weapon: 'Dagger' },
      { ...host, sheet: async () => ({ ...sheet!, bus: { damage } }) } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find(b => b.text === sharedText('rollButtons.damage'))!.click();
    expect(damage).toHaveBeenCalledWith('Dagger', false, 9, 1, undefined, undefined, 'fear');
  });

  it('reports a v2 roll reward bonus that cannot be evaluated once per source, not on every repaint', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const bus = new SheetBus();
    bus.chatRollReward = () => ({ hope: 0, stress: 0, rules: [], problems: [{ source: 'feat-f4', message: 'Crushing Joy: broken' }] });
    const { host } = hostFor({ 'actor-b': c });
    const toast = vi.fn();
    const supported: RollButtonHost = { ...host, playerId: 'player-b', toast,
      sheet: async () => ({ character: c, bus, save: Object.assign(() => undefined, { flush: async () => undefined }) }) };
    for (const id of [9101, 9102]) {
      const box = rollButtons({ ...original, id, source: 'attack,action', rolls: [7, 7], rewardClaimed: false }, supported) as unknown as FakeElement;
      await new Promise(resolve => setTimeout(resolve, 0));
      // A repaint of the same card (the refresh event the chat sends).
      for (const callback of (box as unknown as { listeners: Map<string, Array<() => unknown>> }).listeners.get('refresh-roll-actions') ?? []) await callback();
      await new Promise(resolve => setTimeout(resolve, 0));
    }
    expect(toast.mock.calls.filter(([text]) => String(text).includes('Crushing Joy: broken'))).toHaveLength(1);
  });

  it('offers sender-only pending Risk recovery and flushes before the idempotent claim', async () => {
    const body = new FakeElement('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const order: string[] = [];
    const fetch = vi.fn().mockImplementation(async () => { order.push('claim'); return new Response(null, { status: 204 }); });
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    c.hp = { on: 6, slots: 6, total: 12 };
    c.permanentHp = 2;
    c.pendingDeathRoll = { id: 21, ts: 1000 };
    const message: RollMessage = { ...original, kind: 'dice', deathMove: 'risk',
      deathResult: { outcome: 'hope', hope: 3, fear: 4, adjustedHope: 4, bonus: 1, budget: 4, claimed: false, undying: false } };
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const supported = { ...host, playerId: original.fromId,
      sheet: async () => ({ ...sheet!, save: Object.assign(() => {}, { flush: async () => { order.push('flush'); } }) }) };
    expect(rollContext(message)).toBeNull();
    expect(rollButtons(message, { ...supported, playerId: 'other' })).toBeNull();
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map(b => b.text)).toEqual([sharedText('death.recoveryDialog.apply')]);
    await box.queryAll('button')[0].click();
    const inputs = body.queryAll('input');
    for (const input of inputs.slice(0, 2)) {
      input.value = '2';
      for (const callback of input.listeners.get('change') ?? []) await callback();
    }
    await body.queryAll('button').find(b => b.text === sharedText('death.recoveryDialog.apply'))!.click();
    expect(order).toEqual(['flush', 'claim']);
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ actorId: 'actor-b', roll: { id: 21, ts: 1000 }, hp: 2, stress: 2 });
    expect(message.deathResult!.claimed).toBe(true);
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('requires permanent-cost confirmation before undying conversion and hides stale pending claims', async () => {
    const body = new FakeElement('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    c.hp = { on: 6, slots: 6, total: 12 };
    c.pendingDeathRoll = { id: 21, ts: 1000 };
    const message: RollMessage = { ...original, kind: 'dice', deathMove: 'risk',
      deathResult: { outcome: 'fear', hope: 3, fear: 9, adjustedHope: 3, bonus: 0, budget: 3, claimed: false, undying: true } };
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons(message, { ...host, playerId: original.fromId }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button')[0].click();
    expect(fetch).not.toHaveBeenCalled();
    await body.queryAll('button').find(b => b.text === undyingTexts(message).confirm)!.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ actorId: 'actor-b', roll: { id: 21, ts: 1000 }, undying: true });
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map(b => b.text)).toEqual([sharedText('death.recoveryDialog.apply')]);
    c.pendingDeathRoll = undefined;
    for (const callback of box.listeners.get('refresh-roll-actions') ?? []) await callback();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(0);
  });
  it('offers every player Take damage on a GM adversary damage roll, prefilled with its total and type', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-a': character('Ann', undefined) });
    const takeDamage = vi.fn(async () => 'not ready');
    const damage: RollMessage = { id: 5, ts: 5, fromId: 'dm', from: 'DM', label: 'Ogre · Club', source: 'damage', damageType: 'magic',
      expression: '2d10+4', rolls: [7, 6], total: 17 };
    const box = rollButtons(damage, { ...host, playerId: 'player-a', takeDamage }) as unknown as FakeElement;
    const [button] = box.queryAll('button');
    expect(button.text).toBe(sharedText('rollButtons.takeDamage.button'));
    await button.click();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(takeDamage).toHaveBeenCalledWith(17, 'magic');
    expect(host.toast).toHaveBeenCalledWith('not ready');
    // Untyped damage opens on Physical; a secret roll without the host's takeDamage values offers nothing.
    const plain = rollButtons({ ...damage, damageType: undefined }, { ...host, playerId: 'player-a', takeDamage }) as unknown as FakeElement;
    await plain.queryAll('button')[0].click();
    expect(takeDamage).toHaveBeenLastCalledWith(17, 'physical');
    const secret = rollButtons({ ...damage, secret: true }, { ...host, playerId: 'player-a', takeDamage }) as unknown as FakeElement | null;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(secret?.queryAll('button').some(b => b.className.includes('take-damage')) ?? false).toBe(false);
  });
  it('offers Take damage on a secret GM adversary damage roll with its hidden total and type, never naming the amount', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-a': character('Ann', undefined) });
    const takeDamage = vi.fn(async () => undefined);
    // As players get it: masked dice, total 0, no label or source; only the button's takeDamage values.
    const secret: RollMessage = { id: 6, ts: 6, fromId: 'dm', from: 'DM', secret: true, expression: '2d10', rolls: [0, 0], total: 0,
      takeDamage: { damage: 4217, damageType: 'magic' } };
    const box = rollButtons(secret, { ...host, playerId: 'player-a', takeDamage }) as unknown as FakeElement;
    const [button] = box.queryAll('button');
    expect(button.className).toContain('take-damage');
    expect(button.text).toBe(sharedText('rollButtons.takeDamage.button'));
    expect(button.title).toBe(sharedText('rollButtons.takeDamage.secretTitle'));
    expect([button.text, button.title, ...button.attrs.values()].some(v => String(v).includes('4217'))).toBe(false);
    await button.click();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(takeDamage).toHaveBeenCalledWith(4217, 'magic');
    const untyped = rollButtons({ ...secret, takeDamage: { damage: 9 } }, { ...host, playerId: 'player-a', takeDamage }) as unknown as FakeElement;
    await untyped.queryAll('button')[0].click();
    expect(takeDamage).toHaveBeenLastCalledWith(9, 'physical');
  });
  it('never offers ordinary rewards or reactions for death-move rolls', () => {
    const { host } = hostFor({});
    for (const deathMove of ['avoid', 'risk'] as const) {
      expect(rollButtons({
        id: 1, ts: 1, from: 'Player', fromId: 'player', actorId: 'actor',
        expression: '2d12', rolls: [9, 4], total: 13, kind: 'dice', deathMove,
      }, host)).toBeNull();
    }
  });
  it.each(['hope', 'duality'] as const)('preserves the reaction marker when rerolling %s', reroll => {
    const request = rerollRequestFor({ ...original, source: 'reaction,trait:Agility' }, { title: 'Reroll', source: 'Reroll', die: reroll });
    expect(request?.source?.split(',')).toContain('reaction');
    expect(request?.source?.split(',')).not.toContain('action');
  });
  it('does not reuse consumed help dice or spend the helper Experience again on a reroll', () => {
    const message = { ...original, source: 'action,option:effect:help-1:help',
      helpAlly: { highest: 8, helpers: 1, sourceKeys: ['effect:help-1'], labels: ['Help from Helper', 'Help from Helper - Tactician: Teamwork'] },
      expression: '2d12+3+2', breakdown: [
        { label: 'Hope die', expression: '1d12', rolls: [5], total: 5 },
        { label: 'Fear die', expression: '1d12', rolls: [3], total: 3 },
        { label: 'Agility', expression: '3', rolls: [], total: 3 },
        { label: 'Help from Helper - Tactician: Teamwork', expression: '2', rolls: [], total: 2 },
        { label: 'Help from Helper', expression: '1d8', rolls: [8], total: 8 },
      ] };
    const trigger = { title: 'Reroll', source: 'Reroll', die: 'duality' as const };
    const request = rerollRequestFor(message, trigger);
    expect(request?.expression).toBe('1d12+1d12+3');
    expect(request?.contributions?.map(part => part.label)).toEqual(['Hope die', 'Fear die', 'Agility']);
    expect(request?.source).toBe('action,reroll');
    const live = rerollRequestFor(message, trigger, { label: 'Roll', expression: '2d12+3+2', helpAdvantage: true,
      hostOptions: [{ key: 'effect:help-1', id: 'help', helpAllyDie: 8 }, { key: 'effect:help-1', id: 'experience-0' }],
      contributions: message.breakdown.slice(0, 4) });
    expect(live?.hostOptions).toEqual([]);
    expect(live?.helpAdvantage).toBeUndefined();
    expect(live?.expression).toBe('1d12+1d12+3');
  });

  it.each([
    [[3, 9], false, 9],
    [[7, 7], true, 7],
    [[4, 18], false, 18],
  ] as const)('passes the clicked attack Fear Die into Damage (%s)', async (rolls, critical, fear) => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const damage = vi.fn(() => true);
    const box = rollButtons({ ...original, source: 'attack,action', weapon: 'Dagger', rolls: [...rolls] },
      { ...host, sheet: async () => ({ ...sheet!, bus: { damage } }) } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find((b) => b.text === sharedText('rollButtons.damage'))!.click();
    expect(damage).toHaveBeenCalledWith('Dagger', critical, fear, 0, undefined, undefined, critical ? 'critical' : 'fear');
  });

  it('claims a Hope reward once through the host without locally granting Hope', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const fetch = vi.fn(async (_input: string, _init?: RequestInit) => ({ ok: true, status: 200 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, rolls: [9, 3], rewardClaimed: false }, {
      ...host, playerId: 'player-b',
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const reward = box.queryAll('button')[0];
    expect(reward.text).toBe(sharedText('rollButtons.reward.hope', { hope: 1 }));
    await Promise.all([reward.click(), reward.click()]);
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(fetch.mock.calls[0][0]).toBe('/api/roll-reward');
    expect(JSON.parse(String(fetch.mock.calls[0][1]?.body))).toEqual({
      actorId: 'actor-b', roll: { id: original.id, ts: original.ts },
    });

    expect(c.hope.on).toBe(2);
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it.each([[9, 3], [8, 8]])('never offers standard rewards on reaction rolls (%s)', async (hope, fear) => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-b': character('Bob', undefined) });
    const box = rollButtons({ ...original, source: 'trait:Agility,reaction', rolls: [hope, fear], rewardClaimed: false }, {
      ...host, playerId: 'player-b',
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('offers no Gain Hope on a Tag Team roll but keeps its weapon Damage button', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-b': character('Bob', undefined) });
    const box = rollButtons({ ...original, rolls: [9, 3], rewardClaimed: false, weapon: 'Test Blade',
      source: 'attack,action,option:effect:tagteam-abc12345-1:tag-team' }, { ...host, playerId: 'player-b' } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map(button => button.text)).toEqual([sharedText('rollButtons.damage')]);
  });

  it('offers critical recovery at capped Hope only when Stress is marked, and refreshes after resource edits', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    c.hope.on = c.hope.slots;
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, rolls: [8, 8], rewardClaimed: false }, {
      ...host, playerId: 'player-b',
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].text).toBe(sharedText('rollButtons.reward.critical', { hope: 1, stress: 1 }));
    expect(box.queryAll('button')[0].disabled).toBe(false);
    c.stress.on = 0;
    for (const listener of box.listeners.get('refresh-roll-actions') ?? []) await listener();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(true);
  });

  it('reports a failed claim and allows retry without changing resources or consuming the reward', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: 'Could not save reward' }), { status: 500 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const roll = { ...original, rolls: [9, 3], rewardClaimed: false };
    const box = rollButtons(roll, {
      ...host, playerId: 'player-b',
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button')[0].click();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(host.toast).toHaveBeenCalledWith('Could not save reward');
    expect(roll.rewardClaimed).toBe(false);
    expect(c.hope.on).toBe(2);
    expect(box.queryAll('button')[0].disabled).toBe(false);
  });

  it.each([
    ['Fear', [3, 9], false, 'player-b'],
    ['already claimed', [9, 3], true, 'player-b'],
    ['legacy roll', [9, 3], undefined, 'player-b'],
    ['other roller', [9, 3], false, 'player-a'],
  ] as const)('does not offer reward for %s', async (_name, rolls, rewardClaimed, playerId) => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-b': character('Bob', undefined) });
    const box = rollButtons({ ...original, rolls: [...rolls], rewardClaimed }, {
      ...host, playerId,
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('offers converted Hope rewards and disables capped Hope until a resource refresh', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    c.hope.on = c.hope.slots;
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, outcome: 'hope', rewardClaimed: false }, {
      ...host, playerId: 'player-b',
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(true);
    c.hope.on--;
    for (const listener of box.listeners.get('refresh-roll-actions') ?? []) await listener();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(false);
  });

  it('offers a host-built chat option (Forager\'s consumable choice) and claims it by its ID', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Gatherer', undefined);
    const action = vi.fn(async () => undefined);
    const { host } = hostFor({ forager: c });
    host.sheet = async () => ({ character: c, bus: new SheetBus(), save: Object.assign(() => undefined, { flush: async () => undefined, action }) });
    const message: ChatMessage = { id: 2, ts: 7, fromId: 'player', from: 'Player', actorId: 'forager', text: 'LONG REST\nForager: 1d6 = 6.',
      // The host's own option carries its button and report title, as a claim rule does.
      actionBenefits: { options: [{ id: 'foraged-rune', label: 'Forager: Arcane Rune', sourceOnly: true, exclusiveClaim: true,
        texts: { chatButton: 'Forager: Arcane Rune', reportTitle: 'Forager: Arcane Rune' },
        steps: [{ op: 'inventory', itemId: 'foraged-rune' }] }], actorIds: ['forager'], claimedBy: [], sessionId: 'session', allowSourceOwner: true } };
    const box = rollButtons(message, { ...host, playerId: 'player', sessionId: () => 'session' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const [button] = box.queryAll('button');
    expect(button.text).toBe('Forager: Arcane Rune');
    await button.click();
    expect(action).toHaveBeenCalledWith({ actorId: 'forager', key: '', actionId: 'claim', benefitId: 'foraged-rune', roll: { id: 2, ts: 7 } }, undefined);
    expect(message.actionBenefits!.claimedBy).toEqual(['player']);
  });

  it('offers a player reaction button that opens the character reaction roll without a Difficulty', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag), createElementNS: (_namespace: string, tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const reactionRoll = vi.fn(() => true);
    const { host } = hostFor({ 'actor-b': c });
    host.targetActors = () => [{ id: 'actor-b', name: 'Bob', ownerId: 'player-b' }];
    const bus = new SheetBus();
    bus.reactionRoll = reactionRoll;
    host.sheet = async () => ({
      character: c,
      bus,
      save: Object.assign(() => undefined, { flush: async () => undefined }),
    });
    for (const text of ['Agility Reaction Roll', 'Acid Burrower · Agility Reaction - make an Agility Reaction Roll.']) {
      const prompt: ChatMessage = {
        id: 45, ts: 2000, fromId: 'dm', from: 'DM', text,
        reactionPrompt: { trait: 'Agility' },
      };
      const box = rollButtons(prompt, host as never) as unknown as FakeElement;
      const button = box.queryAll('button')[0];
      expect(button.text).toBe(sharedText('rollButtons.reaction.button', { trait: 'Agility' }));
      await button.click();
      expect(reactionRoll).toHaveBeenLastCalledWith('Agility', 'Agility');
      expect(prompt).not.toHaveProperty('difficulty');
    }
  });
});
