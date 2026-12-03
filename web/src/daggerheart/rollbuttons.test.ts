import { afterEach, describe, expect, it, vi } from 'vitest';
// The v1 post-roll chat flows of the catalog entries (since R3 the live converted entries run them through the v2 path).
import { v1CatalogText } from '../catalog-fixtures';
import { rerollRequest, rollButtons, rollContext, type RollButtonHost, type RollButtonSheet } from './rollbuttons';
import { emptyCharacter, type CharacterSheet } from './data';
import type { ChatMessage, RollMessage } from '../protocol';
import { applyRest, rollTriggerSection } from './engine';
import { SheetBus, type RollRequest, type WeaponDamageAction } from './view';
import type { CompendiumFile } from './compendium';
import { renderLogEntry } from '../chat';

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
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const bus = new SheetBus();
    const control = new FakeElement('span');
    const v2RollActions = vi.fn(async () => [{ section: 'feature' as const, element: control as unknown as HTMLElement }]);
    bus.v2RollActions = v2RollActions;
    const { host } = hostFor({ 'actor-b': c });
    host.sheet = async (id: string) => id === 'actor-b'
      ? { character: c, bus, save: Object.assign(() => undefined, { flush: async () => undefined }) } : undefined;

    const own = rollButtons(original, { ...host, playerId: 'player-b' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    // Task K8: the viewing player decides the otherPlayer audience.
    expect(v2RollActions).toHaveBeenCalledWith(original, 'player-b');
    const group = own.queryAll('div').find(node => node.className === 'roll-action-group feature')!;
    expect(group.children).toContain(control);
    expect(own.hidden).toBe(false);

    // Another player's client asks its own sheets too: their ally and any rules react to this roll (G2b); the sheet selects
    // its rules by audience, so a sheet without such rules returns none.
    v2RollActions.mockClear();
    v2RollActions.mockResolvedValueOnce([]);
    const other = rollButtons(original, { ...host, playerId: 'player-a' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(v2RollActions).toHaveBeenCalledWith(original, 'player-a');
    expect(other.queryAll('span')).not.toContain(control);
    // A client without sheets asks nothing.
    v2RollActions.mockClear();
    rollButtons(original, { ...host, playerId: 'player-c', actorIds: () => [], sheet: async () => undefined });
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(v2RollActions).not.toHaveBeenCalled();
  });
});

describe('cross-player roll buttons', () => {
  it('shows the actual feature source and disabled reason without changing action reports', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Caster', undefined);
    c.loadout = [{ name: 'Invigoration', domain: 'Splendor', level: 10, type: 'Spell', recall: 3,
      text: '**Full feature rules**', automation: { conditionalRollTriggers: [{ id: 'renew', label: 'Restore one use',
        on: 'card:Invigoration', containsDie: 6, splendorAction: 'invigoration' }] } }];
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, source: 'card:Invigoration', kind: 'dice' as const, rolls: [2, 6], total: 8 };
    const box = rollButtons(message, { ...host, supportsSplendorAutomation: () => false,
      supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const button = box.queryAll('button')[0];
    const anchor = box.queryAll('div').find(node => node.className.includes('action-source-anchor'))!;
    const preview = anchor.children.find(node => node.className.includes('roll-source-preview'))!;
    expect(button.disabled).toBe(true);
    expect(button.title).toBe('');
    expect(button.getAttribute('data-chat-action-detail')).toContain('Update the host');
    expect(anchor.tabIndex).toBe(0);
    expect(anchor.getAttribute('aria-describedby')).toBe(preview.id);
    expect(preview.text).toContain('Full feature rules');
    expect(preview.text).toContain('Update the host');
    expect(anchor.listeners.has('mouseenter')).toBe(true);
    expect(anchor.listeners.has('focusin')).toBe(true);
    const enabled = rollButtons(message, { ...host, supportsSplendorAutomation: () => true,
      supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const enabledButton = enabled.queryAll('button')[0];
    const enabledAnchor = enabled.queryAll('div').find(node => node.className.includes('action-source-anchor'))!;
    const enabledPreview = enabledAnchor.children.find(node => node.className.includes('roll-source-preview'))!;
    expect(enabledButton.disabled).toBe(false);
    expect(enabledButton.getAttribute('aria-describedby')).toBe(enabledPreview.id);
    expect(enabledAnchor.tabIndex).toBe(-1);
    expect(enabledAnchor.listeners.has('focusin')).toBe(true);
    expect(enabledPreview.queryAll('strong').map(element => element.text)).toEqual(['Invigoration']);
    expect(enabledPreview.children.some(element => element.className === 'source-preview-detail')).toBe(false);
    expect(enabledButton.getAttribute('data-chat-action-detail')).toBe('Invigoration');

    c.loadout[0].automation!.conditionalRollTriggers![0].description = 'Use on an ally in range.';
    const guided = rollButtons(message, { ...host, supportsSplendorAutomation: () => true,
      supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const guidedPreview = guided.queryAll('div').find(node => node.className.includes('roll-source-preview'))!;
    expect(guidedPreview.text).toContain('Use on an ally in range.');
  });

  it('opens a paid chat follow-up only for its owner while the card remains active', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Caster', undefined);
    c.traits[0].spellcast = true;
    c.loadout = [{ name: 'Thought Delver', domain: 'Grace', level: 5, type: 'Spell', recall: 2, text: '',
      automation: { actions: [{ id: 'delve', label: 'Deeper thoughts', chatOnly: true, actionRoll: { trait: 'spellcast' } }] } }];
    const featureAction = vi.fn(() => true);
    const { host } = hostFor({});
    const supported = { ...host, playerId: 'player-b', supportsDomainCardAutomation: () => true,
      sheet: async () => ({ character: c, bus: { featureAction } as unknown as SheetBus, save: () => {} }) };
    const message: ChatMessage = { id: 1, ts: 1, fromId: 'player-b', from: 'Caster', actorId: 'caster', text: 'Paid 1 Hope.',
      actionFollowUp: { name: 'Thought Delver', id: 'delve', label: 'Deeper thoughts' } };
    expect(rollButtons(message, { ...supported, playerId: 'other' })).toBeNull();
    expect(rollButtons(message, { ...supported, supportsDomainCardAutomation: () => false })).toBeNull();
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.text).toBe('Deeper thoughts');
    await box.queryAll('button')[0].click();
    expect(featureAction).toHaveBeenCalledWith('Thought Delver', 'delve');
    // Opening and canceling a roll must not consume the chat follow-up.
    for (const refresh of box.listeners.get('refresh-roll-actions') ?? []) await refresh();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(1);
    c.vault.push(c.loadout.pop()!);
    for (const refresh of box.listeners.get('refresh-roll-actions') ?? []) await refresh();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.hidden).toBe(true);
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('offers Hideous Retribution on allied incoming-damage reports and opens the card reaction', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const catalog = JSON.parse(v1CatalogText('domain-cards'));
    const c = character('Caster', undefined);
    c.loadout = [{ name: 'Hideous Retribution', domain: 'Dread', level: 2, type: 'Spell', recall: 2, text: '',
      automation: catalog.entries.find((card: { id: string }) => card.id === 'hideous-retribution').automation }];
    const reaction = vi.fn(() => true);
    const { host } = hostFor({});
    const supported = { ...host, actorIds: () => ['caster'], sheet: async () => ({
      character: c, bus: { featureAction: reaction } as unknown as SheetBus, save: () => {},
    }) };
    const message: ChatMessage = { id: 1, ts: 1, fromId: 'ally-player', from: 'Ally', actorId: 'ally', text: 'Damage taken.', incomingDamage: true };
    const ally = rollButtons(message, supported) as unknown as FakeElement;
    const own = rollButtons({ ...message, actorId: 'caster' }, supported) as unknown as FakeElement;
    const ordinary = rollButtons({ ...message, incomingDamage: undefined }, supported);
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(ally.queryAll('button')[0].text).toBe('Hideous Retribution reaction');
    expect(own.text).not.toContain('Hideous Retribution');
    expect(ordinary).toBeNull();
    await ally.queryAll('button')[0].click();
    expect(reaction).toHaveBeenCalledWith('Hideous Retribution', 'reaction');
    const inactive = rollButtons(message, { ...supported, isActorActive: () => false }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(inactive.text).toBe('');
  });

  it('task Z4: offers a v2 sheet\'s allyDamage actions on allied incoming-damage reports, disabled by their blocker', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Caster', undefined);
    const run = vi.fn(async () => '');
    const reactions = vi.fn(async () => [{ key: 'card-1/action-reaction', text: 'Hideous Retribution reaction', run },
      { key: 'card-2/action-react', text: 'Other reaction', blocker: 'No Spellcast trait is available', run }]);
    const { host } = hostFor({});
    const supported = { ...host, actorIds: () => ['caster'], sheet: async () => ({
      character: c, bus: { v2AllyDamageReactions: reactions } as unknown as SheetBus, save: () => {},
    }) };
    const message: ChatMessage = { id: 1, ts: 1, fromId: 'ally-player', from: 'Ally', actorId: 'ally', text: 'Damage taken.', incomingDamage: true };
    const ally = rollButtons(message, supported) as unknown as FakeElement;
    const own = rollButtons({ ...message, actorId: 'caster' }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const [first, second] = ally.queryAll('button');
    expect([first.text, second.text]).toEqual(['Hideous Retribution reaction', 'Other reaction']);
    expect([first.disabled, second.disabled]).toEqual([false, true]);
    expect(second.title).toBe('No Spellcast trait is available');
    expect(first.title).toBe('Use when this ally is within Close range and you can see the attacker.');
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

  it('recognizes Invigoration Hope dice and gates its restoration on a rolled six', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Caster', undefined);
    c.loadout = [{ name: 'Invigoration', domain: 'Splendor', level: 10, type: 'Spell', recall: 3, text: '',
      automation: { conditionalRollTriggers: [{ id: 'renew', label: 'Restore one use', on: 'card:Invigoration',
        containsDie: 6, splendorAction: 'invigoration' }] } }];
    const { host } = hostFor({ 'actor-b': c });
    const supported = { ...host, supportsSplendorAutomation: () => true, supportsDomainCardAutomation: () => true };
    const message = { ...original, source: 'card:Invigoration', kind: 'dice' as const, rolls: [2, 6], total: 8 };
    expect(rollContext(message)?.dice).toEqual([2, 6]);
    const success = rollButtons(message, supported) as unknown as FakeElement;
    const failure = rollButtons({ ...message, rolls: [2, 3], total: 5 }, supported) as unknown as FakeElement;
    const old = rollButtons(message, { ...supported, supportsSplendorAutomation: () => false }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(success.text).toContain('Restore one use');
    expect(failure.text).not.toContain('Restore one use');
    expect(old.queryAll('button').find(button => button.text === 'Restore one use')!.disabled).toBe(true);
  });

  it('offers Reassurance only on another player action and leaves rerolling to the host', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Support', undefined);
    c.loadout = [{ name: 'Reassurance', domain: 'Splendor', level: 1, type: 'Ability', recall: 0, text: '',
      automation: { uses: { max: 1, per: 'rest' }, conditionalRollTriggers: [{
        id: 'use', label: 'Reassurance', on: 'action', audience: 'ally', otherPlayerOnly: true, hostRollAction: true, reroll: 'duality',
      }] } }];
    const { host, sent } = hostFor({ 'actor-a': c });
    const supported = { ...host, playerId: 'player-a', supportsDomainCardAutomation: () => true };
    const ally = rollButtons(original, supported) as unknown as FakeElement;
    const own = rollButtons({ ...original, fromId: 'player-a' }, supported) as unknown as FakeElement;
    const reaction = rollButtons({ ...original, source: 'reaction' }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(ally.text).toContain('Reassurance');
    expect(ally.queryAll('button').map(button => button.text)).toEqual(['Reassurance']);
    expect(own.text).not.toContain('Reassurance');
    expect(reaction.text).not.toContain('Reassurance');
    await ally.queryAll('button').find(button => button.text.includes('Reassurance'))!.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ actorId: 'actor-a', key: 'card:Reassurance', roll: { id: original.id, ts: original.ts } });
    expect(sent).toHaveLength(0);
  });

  it('carries the original Rage Up snapshot to damage and resolves legacy attacks from the card', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Fighter', undefined);
    c.loadout = [{ name: 'Rage Up', domain: 'Blade', level: 6, type: 'Ability', recall: 1, text: 'Current rules' }];
    const damage = vi.fn((..._args: unknown[]) => true);
    const { host } = hostFor({ 'actor-b': c });
    const supported = { ...host, playerId: original.fromId,
      sheet: async () => ({ character: c, bus: { damage } as unknown as SheetBus, save: Object.assign(() => undefined, { flush: async () => undefined }) }) };
    const source = { name: 'Rage Up', text: 'Original rules', source: 'Copycat - Blade - Level 6 Ability' };
    const attack = { ...original, source: 'action,attack,option:card:Copycat/Rage Up:rage1,linkedDamage:12', weapon: 'Dagger',
      breakdown: [{ label: 'Rage Up', expression: '0', total: 0, rolls: [], rollSource: source }] };
    const snapshot = rollButtons(attack, supported) as unknown as FakeElement;
    const legacy = rollButtons({ ...attack, source: 'action,attack,linkedDamage:6', breakdown: undefined }, supported) as unknown as FakeElement;
    const ordinary = rollButtons({ ...attack, source: 'action,attack', breakdown: undefined }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await snapshot.queryAll('button').find(button => button.text === 'Damage')!.click();
    expect(damage.mock.calls[0][4]).toBe(12);
    expect(damage.mock.calls[0][8]).toEqual(source);
    await legacy.queryAll('button').find(button => button.text === 'Damage')!.click();
    expect(damage.mock.calls[1][8]).toEqual({ name: 'Rage Up', text: 'Current rules', source: 'Blade - Level 6 Ability' });
    await ordinary.queryAll('button').find(button => button.text === 'Damage')!.click();
    expect(damage.mock.calls[2][4]).toBeUndefined();
    expect(damage.mock.calls[2][8]).toBeUndefined();

    const rage = c.loadout[0];
    c.loadout = [{ name: 'Copycat', domain: 'Midnight', level: 8, type: 'Ability', recall: 1, text: '',
      borrowedCard: { sourceActorId: 'other', sourceActorName: 'Other', card: rage } }];
    const copied = rollButtons({ ...attack, breakdown: undefined }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await copied.queryAll('button').find(button => button.text === 'Damage')!.click();
    expect(damage.mock.calls[3][8]).toEqual({ name: 'Rage Up', text: 'Current rules', source: 'Copycat - Blade - Level 6 Ability' });
  });

  it('offers the correct Blade chat actions and carries Rage Up only from the clicked attack', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const catalog = JSON.parse(v1CatalogText('domain-cards'));
    const c = character('Fighter', undefined);
    c.loadout = ['not-good-enough', 'glancing-blow', 'whirlwind'].map(id => {
      const card = catalog.entries.find((entry: { id: string }) => entry.id === id);
      return { name: card.name, domain: card.domain, type: card.cardType, level: card.level, recall: card.recall, text: card.text, automation: card.automation };
    });
    const damage = vi.fn((..._args: unknown[]) => true);
    const { host, sent } = hostFor({ 'actor-b': c });
    const supported = { ...host, playerId: original.fromId, supportsDomainCardAutomation: () => true, supportsGlancingBlowDamage: () => true,
      supportsSorcererAutomation: () => true,
      sheet: async () => ({ character: c, bus: { damage } as unknown as SheetBus, save: Object.assign(() => undefined, { flush: async () => undefined }) }) };
    const attack = { ...original, source: 'action,attack,linkedDamage:6', weapon: 'Dagger', difficulty: 20 };
    const failed = rollButtons(attack, supported) as unknown as FakeElement;
    const oldHost = rollButtons(attack, { ...supported, supportsGlancingBlowDamage: () => false }) as unknown as FakeElement;
    const success = rollButtons({ ...attack, difficulty: 10 }, supported) as unknown as FakeElement;
    const dice = rollButtons({ ...original, kind: 'damage', source: 'damage', expression: '2d8', rolls: [1, 5], total: 6, breakdown: undefined }, supported) as unknown as FakeElement;
    const noDice = rollButtons({ ...original, kind: 'damage', source: 'damage', expression: '2d8', rolls: [3, 5], total: 8, breakdown: undefined }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(failed.text).toContain('Glancing Blow');
    expect(oldHost.queryAll('button').find(button => button.text.includes('Glancing Blow'))!.disabled).toBe(true);
    expect(failed.text).not.toContain('Whirlwind');
    expect(success.text).toContain('Whirlwind');
    expect(success.text).not.toContain('Glancing Blow');
    expect(dice.text).toContain('Not Good Enough');
    expect(noDice.text).not.toContain('Not Good Enough');
    await failed.queryAll('button').find(button => button.text === 'Damage')!.click();
    expect(damage).toHaveBeenCalledWith('Dagger', false, 9, 0, 6, undefined, 'fear');
    await failed.queryAll('button').find(button => button.text.includes('Glancing Blow'))!.click();
    expect(damage).toHaveBeenCalledTimes(2);
    expect(damage.mock.calls[1].slice(0, 5)).toEqual(['Dagger', false, 9, 0, 0]);
    expect(sent).toHaveLength(0);
    expect(fetch).not.toHaveBeenCalled();
    expect(c.stress.on).toBe(2);
    const action = damage.mock.calls[1][5] as WeaponDamageAction;
    await action.submit({ label: 'Dagger damage', expression: '2d8+1d6' });
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({
      key: 'card:Glancing Blow', actionId: 'use', roll: { id: original.id, ts: original.ts },
      damage: { expression: '2d8+1d6' },
    });
    expect(action.pending?.blocker?.()).toContain('already used');
    fetch.mockResolvedValueOnce(new Response(JSON.stringify({ error: 'Not enough STRESS.' }), { status: 400 }));
    const retry = rollButtons({ ...attack, id: 22, featureUses: [] }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await retry.queryAll('button').find(button => button.text.includes('Glancing Blow'))!.click();
    expect(damage).toHaveBeenCalledTimes(3);
    const retryAction = damage.mock.calls[2][5] as WeaponDamageAction;
    await expect(retryAction.submit({ label: 'Dagger damage', expression: '2d8' })).rejects.toThrow('Not enough STRESS.');
    expect(sent).toHaveLength(0);
    expect(c.stress.on).toBe(2);
  });

  it('hides both Endless Charisma alternatives once either choice has been used', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const catalog = JSON.parse(v1CatalogText('domain-cards'));
    const entry = catalog.entries.find((card: { id: string }) => card.id === 'endless-charisma');
    const c = character('Caster', undefined);
    c.loadout = [{ name: entry.name, domain: 'Grace', type: 'Ability', level: 7, recall: 1, text: '',
      automation: entry.automation }];
    const { host } = hostFor({ 'actor-b': c });
    const supported = { ...host, playerId: original.fromId, supportsDomainCardAutomation: () => true };
    const message = { ...original, source: 'action,trait:Presence' };
    const ready = rollButtons(message, supported) as unknown as FakeElement;
    const attack = rollButtons({ ...message, source: 'action,attack,trait:Presence' }, supported) as unknown as FakeElement;
    const spent = rollButtons({ ...message, featureUses: ['actor-b:card:Endless Charisma:group:charisma-reroll'] }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(ready.queryAll('button').filter(button => button.text.includes('Endless Charisma'))).toHaveLength(2);
    expect(attack.queryAll('button').filter(button => button.text.includes('Endless Charisma'))).toHaveLength(0);
    expect(spent.queryAll('button').filter(button => button.text.includes('Endless Charisma'))).toHaveLength(0);
  });

  it('gates Blink Out by host capability and sends the chosen Hope from the success dialog', async () => {
    const body = new FakeElement('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Caster', undefined);
    c.loadout = [{ name: 'Blink Out', domain: 'Arcana', level: 4, type: 'Spell', recall: 1, text: '',
      automation: { conditionalRollTriggers: [{ id: 'teleport', label: 'Blink Out: spend Hope', on: 'card:Blink Out',
        when: 'success', difficulty: 12, spendHopeAmount: true }] } }];
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, source: 'action,spellcast,card:Blink Out', difficulty: 12 };
    const supported = { ...host, playerId: original.fromId, supportsDomainCardAutomation: () => true };
    const box = rollButtons(message, supported) as unknown as FakeElement;
    const old = rollButtons(message, { ...supported, supportsDomainCardAutomation: () => false }) as unknown as FakeElement;
    const failed = rollButtons({ ...message, total: 11 }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const button = box.queryAll('button').find(b => b.text === 'Blink Out: spend Hope')!;
    expect(old.queryAll('button').find(b => b.text === button.text)!.disabled).toBe(true);
    expect(failed.text).not.toContain('Blink Out');
    await button.click();
    const dialog = body.queryAll('dialog')[0];
    const input = dialog.queryAll('input')[0];
    const go = dialog.queryAll('button').find(b => b.text === 'Spend Hope')!;
    input.value = '3';
    await go.click();
    expect(fetch).not.toHaveBeenCalled();
    input.value = '2';
    await go.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ actorId: 'actor-b', key: 'card:Blink Out', actionId: 'teleport', amount: 2 });
  });

  it('offers an exclusive Slayer reward at full Hope, blocks full pools and old hosts, and excludes reactions', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Warrior', { name: 'Slayer', automation: {
      classResourceOnly: true, hopeReward: { resource: 'slayer-dice', amount: 1, roll: 'action' },
      resources: [{ id: 'slayer-dice', label: 'Slayer Dice', initial: 0, max: 3 }],
    } });
    c.hope.on = c.hope.slots;
    c.resources!['slayer-dice'] = 1;
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, rolls: [10, 3], rewardClaimed: false };
    const supported = { ...host, playerId: original.fromId, supportsRollRewards: () => true, supportsWarriorAutomation: () => true };
    const box = rollButtons(message, supported) as unknown as FakeElement;
    const old = rollButtons(message, { ...supported, supportsWarriorAutomation: () => false }) as unknown as FakeElement;
    const reaction = rollButtons({ ...message, source: 'action,reaction' }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const gain = box.queryAll('button').find(b => b.text === 'Gain a Slayer Die instead of Hope')!;
    expect(gain.disabled).toBe(false);
    expect(box.queryAll('button').find(b => b.text === 'Gain 1 Hope')!.disabled).toBe(true);
    expect(old.queryAll('button').find(b => b.text === gain.text)!.disabled).toBe(true);
    expect(reaction.text).not.toContain('Slayer Die instead');
    await gain.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ reward: 'slayer' });
    expect(box.text).not.toContain('Slayer Die instead');
    c.resources!['slayer-dice'] = 3;
    const full = rollButtons({ ...message, rewardClaimed: false }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(full.queryAll('button').find(b => b.text === gain.text)!.disabled).toBe(true);
  });

  it('offers Favor as an exclusive Hope reward at full Hope and gates old hosts', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Warlock', { name: 'Favor', automation: { hopeReward: { favor: 1, roll: 'action' } } });
    c.hope.on = c.hope.slots;
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, rolls: [10, 3], rewardClaimed: false };
    const supported = { ...host, playerId: original.fromId, supportsRollRewards: () => true, supportsWarlockAutomation: () => true };
    const box = rollButtons(message, supported) as unknown as FakeElement;
    const old = rollButtons(message, { ...supported, supportsWarlockAutomation: () => false }) as unknown as FakeElement;
    const reaction = rollButtons({ ...message, source: 'reaction' }, supported) as unknown as FakeElement;
    const critical = rollButtons({ ...message, rolls: [10, 10] }, supported) as unknown as FakeElement;
    const failed = rollButtons({ ...message, difficulty: 99 }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const favor = box.queryAll('button').find(b => b.text === 'Gain 1 Favor instead of Hope')!;
    expect(favor.disabled).toBe(false);
    expect(box.queryAll('button').find(b => b.text === 'Gain 1 Hope')!.disabled).toBe(true);
    expect(old.queryAll('button').find(b => b.text === favor.text)!.disabled).toBe(true);
    for (const other of [reaction, critical, failed]) expect(other.text).not.toContain('Favor instead');
    await favor.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ reward: 'favor' });
    expect(box.text).not.toContain('Favor instead');
    expect(box.text).not.toContain('Gain 1 Hope');
  });

  it('does not hide repeatable Fearsome Attack after a previous use', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Warlock', { name: 'Fearsome Attack', automation: {
      rollTriggers: [{ id: 'reroll', label: 'Fearsome Attack', on: 'damage', damageDice: 'reroll', repeatable: true, cost: { favor: 1 } }],
    } });
    c.resources = { favor: 3 };
    c.features.push({ name: 'Favor', text: '', source: 'Warlock', automation: { resources: [{ id: 'favor', label: 'Favor', initial: 3 }] } });
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, kind: 'damage', source: 'damage', featureUses: ['actor-b:feat:Fearsome Attack:reroll'] };
    const box = rollButtons(message, { ...host, playerId: original.fromId,
      supportsSorcererAutomation: () => true, supportsWarlockAutomation: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').find(b => b.text.includes('Fearsome Attack'))!.disabled).toBe(false);
  });

  it('gates Sorcerer damage selections on host support without changing manual actions', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Sorcerer', { name: 'Volatile Magic', automation: {
      actions: [{ id: 'use', label: 'Volatile Magic', cost: { hope: 3 } }],
      rollTriggers: [{ id: 'reroll', label: 'Volatile Magic', on: 'damage', magicOnly: true, damageDice: 'reroll' }],
    } });
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, kind: 'damage', source: 'damage,magicdamage' };
    const old = rollButtons(message, { ...host, playerId: 'player-b' }) as unknown as FakeElement;
    const supported = rollButtons(message, { ...host, playerId: 'player-b', supportsSorcererAutomation: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const oldButton = old.queryAll('button').find(b => b.text === 'Volatile Magic')!;
    const newButton = supported.queryAll('button').find(b => b.text === 'Volatile Magic')!;
    expect(oldButton.disabled).toBe(true);
    expect(oldButton.title).toContain('Update the host');
    expect(newButton.disabled).toBe(false);
    expect(c.features[0].automation!.actions).toHaveLength(1);
  });

  it('offers the Fear alternative beside Hope, gates old hosts, and excludes reactions and criticals', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const confirm = vi.fn(() => { throw new Error('Native prompts are forbidden'); });
    vi.stubGlobal('window', { confirm });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Seraph', { name: 'Ethereal Visage', automation: {
      hopeReward: { removeFear: 1, roll: 'trait:Presence' },
    } });
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, rolls: [10, 3], source: 'action,trait:Presence', rewardClaimed: false };
    const supported = { ...host, playerId: original.fromId, supportsRollRewards: () => true, supportsSeraphAutomation: () => true };
    const old = rollButtons(message, { ...supported, supportsSeraphAutomation: () => false }) as unknown as FakeElement;
    const box = rollButtons(message, supported) as unknown as FakeElement;
    const reaction = rollButtons({ ...message, source: 'reaction,trait:Presence' }, supported) as unknown as FakeElement;
    const critical = rollButtons({ ...message, rolls: [10, 10] }, supported) as unknown as FakeElement;
    const failed = rollButtons({ ...message, difficulty: 99 }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.text).toContain('Gain 1 Hope');
    expect(box.text).toContain('Remove 1 Fear instead');
    expect(old.queryAll('button').find(b => b.text === 'Remove 1 Fear instead')!.disabled).toBe(true);
    expect(reaction.text).not.toContain('Remove 1 Fear');
    expect(critical.text).not.toContain('Remove 1 Fear');
    expect(failed.text).not.toContain('Remove 1 Fear');
    await box.queryAll('button').find(b => b.text === 'Remove 1 Fear instead')!.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ reward: 'removeFear', actorId: 'actor-b' });
    expect(confirm).not.toHaveBeenCalled();
    expect(box.text).not.toContain('Gain 1 Hope');
    expect(box.text).not.toContain('Remove 1 Fear');
  });

  it('offers each Prayer Die on unlinked plain rolls and gates unsupported hosts', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Seraph', undefined);
    c.effects = [1, 2].map(n => ({ id: `pool-prayer-${n}`, name: `Prayer Dice ${n}`, kind: 'buff', dicePool: 'prayer',
      rollTriggers: [{ id: 'spend', label: `Prayer Dice: +3 (die ${n})`, on: 'any', audience: 'any', addDice: '3', endEffect: `Prayer Dice ${n}` }] }));
    const { host } = hostFor({ seraph: c });
    const message: RollMessage = { id: 1, ts: 1, fromId: 'ally', from: 'Ally', expression: '1d6', rolls: [4], total: 4 };
    const old = rollButtons(message, host) as unknown as FakeElement;
    const box = rollButtons(message, { ...host, supportsSeraphAutomation: () => true, supportsPartyFeatures: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(2);
    expect(box.queryAll('button').every(b => !b.disabled)).toBe(true);
    expect(old.queryAll('button').every(b => b.disabled)).toBe(true);
  });

  it('gates effect die-adjustment buttons on the host capability', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    c.effects = [{ id: 'contact', name: 'Contacts Everywhere', kind: 'buff', rollTriggers: [
      { id: 'hope', label: '+3 Hope', on: 'action', requiresEffect: 'Contacts Everywhere', endEffect: 'Contacts Everywhere', dualityDieBonus: { die: 'hope', value: 3 } },
      { id: 'fear', label: '+3 Fear', on: 'action', requiresEffect: 'Contacts Everywhere', endEffect: 'Contacts Everywhere', dualityDieBonus: { die: 'fear', value: 3 } },
    ] }];
    const { host } = hostFor({ 'actor-b': c });
    const oldHost = rollButtons(original, { ...host, playerId: 'player-b' }) as unknown as FakeElement;
    const newHost = rollButtons(original, { ...host, playerId: 'player-b', supportsDualityDieBonus: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(oldHost.queryAll('button').map(b => b.disabled)).toEqual([true, true]);
    expect(newHost.queryAll('button').map(b => b.disabled)).toEqual([false, false]);
    expect(oldHost.queryAll('button')[0].title).toContain('Update the host');
    const spent = rollButtons({ ...original, featureUses: ['actor-b:effectBonus:Contacts Everywhere'] },
      { ...host, playerId: 'player-b', supportsDualityDieBonus: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(spent.queryAll('button')).toHaveLength(0);
  });

  it('gates Guardian chat actions on host support and retains them after spending the activation', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', { name: 'Unstoppable', automation: {
      uses: { max: 1, per: 'longRest' },
      rollTriggers: [{ id: 'advance', label: 'Increase die', on: 'damage', requiresEffect: 'Unstoppable',
        advanceEffect: 'Unstoppable', usesSource: false }],
    } });
    c.effects = [{ id: 'unstoppable', name: 'Unstoppable', kind: 'buff', counter: { value: 1, max: 4 } }];
    c.usage['feat:Unstoppable'] = { used: 1, per: 'longRest' };
    const { host } = hostFor({ 'actor-b': c });
    const message = { ...original, kind: undefined, source: 'damage' };
    const unsupported = rollButtons(message, { ...host, playerId: 'player-b' }) as unknown as FakeElement;
    const supported = rollButtons(message, { ...host, playerId: 'player-b', supportsGuardianRolls: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const blocked = unsupported.queryAll('button').find(b => b.text === 'Increase die')!;
    expect(blocked.disabled).toBe(true);
    expect(blocked.title).toContain('Update the host');
    expect(supported.queryAll('button').find(b => b.text === 'Increase die')!.disabled).toBe(false);
    const used = rollButtons({ ...message, featureUses: ['actor-b:feat:Unstoppable:advance'] },
      { ...host, playerId: 'player-b', supportsGuardianRolls: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(used.queryAll('button').some(b => b.text === 'Increase die')).toBe(false);
  });

  it('continues only the latest owned active Deathrun with dice remaining and rechecks on click', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    c.effects = [{ id: 'run', name: 'Deathrun', kind: 'buff', deathrun: true,
      counter: { value: 1, max: 10 }, deathrunRemaining: [0, 1, 2],
      deathrunRoll: { expression: '3d8', total: 12, rolls: [5, 4, 3] } }];
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const damage = vi.fn(() => true);
    const bus = new SheetBus();
    bus.damage = damage;
    const flush = vi.fn(() => new Promise<void>(() => {}));
    const supported = { ...host, playerId: original.fromId, supportsDomainCardAutomation: () => true,
      sheet: async () => ({ ...sheet!, bus, save: Object.assign(() => {}, { flush }) }) };
    const message: RollMessage = { ...original, kind: 'dice', source: 'damage', weapon: 'Dagger',
      deathrun: { effectId: 'run', count: 0 } };
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const next = box.queryAll('button').find(button => button.text === 'Continue Deathrun')!;
    expect(next).toBeDefined();
    await next.click();
    expect(flush).not.toHaveBeenCalled();
    expect(damage).toHaveBeenCalledWith('Dagger');
    c.effects[0].counter!.value = 2;
    await next.click();
    expect(damage).toHaveBeenCalledTimes(1);
    expect(host.toast).toHaveBeenCalledWith(expect.stringContaining('no longer current'));
    for (const variant of [
      { ...message },
      { ...message, deathrun: { effectId: 'ended', count: 1 } },
      { ...message, fromId: 'another-player', deathrun: { effectId: 'run', count: 1 } },
    ]) {
      const stale = rollButtons(variant, supported) as unknown as FakeElement;
      await new Promise(resolve => setTimeout(resolve, 0));
      expect(stale.queryAll('button').some(button => button.text === 'Continue Deathrun')).toBe(false);
    }
    c.effects[0].deathrunRemaining = [0];
    const exhausted = rollButtons({ ...message, deathrun: { effectId: 'run', count: 1 } }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(exhausted.queryAll('button').some(button => button.text === 'Continue Deathrun')).toBe(false);
  });

  it('carries Honed Proficiency from only the clicked attack into damage', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const damage = vi.fn(() => true);
    const box = rollButtons({ ...original, source: 'attack,action,proficiency:1', weapon: 'Dagger' },
      { ...host, sheet: async () => ({ ...sheet!, bus: { damage } }) } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find(b => b.text === 'Damage')!.click();
    expect(damage).toHaveBeenCalledWith('Dagger', false, 9, 1, undefined, undefined, 'fear');
  });

  it('opens Focus Cannon damage only on its own Instinct roll without paying Focus again', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', { name: 'Focus Cannon', automation: {
      rollTriggers: [{ id: 'damage', label: 'Focus Cannon damage', on: 'feat:Focus Cannon', damage: { dice: 'd20+3', type: 'magic' } }],
    } });
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const spellDamage = vi.fn(() => true);
    const box = rollButtons({ ...original, source: 'action,trait:Instinct,feat:Focus Cannon' },
      { ...host, sheet: async () => ({ ...sheet!, bus: { spellDamage } }) } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find(b => b.text === 'Focus Cannon damage')!.click();
    expect(spellDamage).toHaveBeenCalledWith('Focus Cannon damage', { dice: 'd20+3', type: 'magic' }, false, expect.any(Function), undefined,
      expect.objectContaining({ key: 'feat:Focus Cannon', action: c.features[0].automation!.rollTriggers![0] }));
  });

  it('pays a non-fixed damage reaction and consumes its shared use only after sending', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const automation = { uses: { max: 1, per: 'longRest' as const }, conditionalRollTriggers: [
      { id: 'damage', label: 'Spell damage', on: 'card:Spell', cost: { hope: 1 }, damage: { dice: 'd12+4', type: 'magic' as const } },
    ] };
    c.loadout = [{ name: 'Spell', domain: 'Dread', level: 1, type: 'Spell', recall: 0, text: '', automation }];
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const spellDamage = vi.fn<NonNullable<SheetBus['spellDamage']>>(() => true);
    const message = { ...original, source: 'action,spellcast,card:Spell' };
    const box = rollButtons(message, { ...host, supportsDomainCardAutomation: () => true,
      sheet: async () => ({ ...sheet!, bus: { spellDamage } }) } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find(button => button.text.startsWith('Spell damage'))!.click();
    expect(c.hope.on).toBe(2);
    expect(c.usage['card:Spell']).toBeUndefined();
    const onSent = spellDamage.mock.calls[0][3];
    const pending = spellDamage.mock.calls[0][5]!;
    expect(pending.blocker!()).toBeNull();
    c.vault.push(c.loadout.pop()!);
    expect(pending.blocker!()).toContain('no longer available');
    c.loadout.push(c.vault.pop()!);
    onSent();
    expect(c.hope.on).toBe(1);
    expect(c.usage['card:Spell']).toEqual({ used: 1, per: 'longRest' });
    expect(pending.blocker!()).toContain('already used');
  });

  it('labels Pummeljoy critical Melee claims with both additional rewards', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', { name: 'Pummeljoy', automation: { criticalMelee: { hope: 1, stress: 1, proficiency: 1 } } });
    c.activeWeapons = [{ name: 'Strike', range: 'Melee' }] as CharacterSheet['activeWeapons'];
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, source: 'attack,action', weapon: 'Strike', rolls: [7, 7], rewardClaimed: false },
      { ...host, playerId: 'player-b', supportsRollRewards: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').some(b => b.text === 'Gain 2 Hope / Clear 2 Stress')).toBe(true);
  });

  it('reports a v2 roll reward bonus that cannot be evaluated once per source, not on every repaint (task F4)', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const bus = new SheetBus();
    bus.v2RollReward = () => ({ hope: 0, stress: 0, rules: [], problems: [{ source: 'feat-f4', message: 'Crushing Joy: broken' }] });
    const { host } = hostFor({ 'actor-b': c });
    const toast = vi.fn();
    const supported: RollButtonHost = { ...host, playerId: 'player-b', supportsRollRewards: () => true, toast,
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

  it('groups roll results, the rolling feature\'s effects and other features\' triggers into styled sections', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', { name: 'Luckbender', automation: {
      rollTriggers: [{ id: 'reroll', label: 'Luckbender: reroll', on: 'action', reroll: 'duality' }],
    } });
    c.loadout = [
      { name: 'Spell', domain: 'Arcana', level: 1, type: 'Spell', recall: 0, text: '', automation: { conditionalRollTriggers: [
        { id: 'damage', label: 'Spell damage', on: 'card:Spell', damage: { dice: 'd8', type: 'magic' } },
        { id: 'stress', label: 'Spell: target marks Stress', on: 'card:Spell', cost: { stress: 1 } },
      ] } },
      { name: 'Observe', domain: 'Codex', level: 1, type: 'Ability', recall: 0, text: '', automation: { conditionalRollTriggers: [
        { id: 'ask', label: 'Observe: ask', on: 'trait:Instinct' },
      ] } },
    ];
    const { host } = hostFor({ 'actor-b': c });
    const supported = { ...host, playerId: 'player-b', supportsRollRewards: () => true, supportsDomainCardAutomation: () => true };
    const sections = (box: FakeElement) => box.children.map(group => [group.className,
      ...group.children.map(button => `${button.className}|${button.text}`)]);
    const spell = rollButtons({ ...original, source: 'action,spellcast,trait:Instinct,card:Spell', rolls: [9, 3], rewardClaimed: false },
      supported) as unknown as FakeElement;
    const observed = rollButtons({ ...original, source: 'action,trait:Instinct,featureAction:card:Observe:observe,card:Observe' },
      supported) as unknown as FakeElement;
    const generic = rollButtons({ ...original, source: 'action,trait:Instinct' }, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(sections(spell)).toEqual([
      ['roll-action-group result', 'small primary|Gain 1 Hope', 'small primary|Spell damage'],
      ['roll-action-group feature', 'small|Spell: target marks Stress (1 Stress)'],
      ['roll-action-group other', 'small related|Luckbender: reroll', 'small related|Observe: ask'],
    ]);
    expect(sections(observed).map(group => group[0])).toEqual(['roll-action-group feature', 'roll-action-group other']);
    expect(sections(observed)[0]).toContain('small|Observe: ask');
    expect(sections(generic).flat()).toContain('small related|Observe: ask');
  });

  it('assigns configured content roll triggers to valid sections', () => {
    const files = ['ancestries', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations'];
    const triggers: Array<{ id: string; on: string; file: string; rollSection?: string }> = [];
    const walk = (node: unknown, file: string): void => {
      if (Array.isArray(node)) { node.forEach(child => walk(child, file)); return; }
      if (!node || typeof node !== 'object') return;
      for (const [key, value] of Object.entries(node)) {
        if ((key === 'rollTriggers' || key === 'conditionalRollTriggers') && Array.isArray(value)) {
          triggers.push(...value.map(trigger => ({ ...trigger, file })));
        }
        walk(value, file);
      }
    };
    for (const file of files) {
      walk(JSON.parse(v1CatalogText(file)), file);
    }
    expect(triggers.length).toBeGreaterThan(100);
    expect(triggers.filter(t => t.rollSection && !['result', 'feature', 'other'].includes(t.rollSection))).toEqual([]);
    const section = (file: string, id: string, on: string) => {
      const trigger = triggers.find(t => t.file === file && t.id === id && t.on === on)!;
      return rollTriggerSection({ key: 'feat:x', source: 'x', automation: {}, trigger: trigger as never }, '');
    };
    expect(section('domain-cards', 'damage', 'card:Stunning Sunlight')).toBe('result');
    expect(section('domain-cards', 'damage', 'card:Fireball')).toBe('result');
    expect(section('domain-cards', 'damage', 'card:Damnation')).toBe('result');
    expect(section('domain-cards', 'fail-stress', 'card:Blighting Strike')).toBe('feature');
    expect(section('domain-cards', 'heal', 'damage')).toBe('feature');
    expect(section('domain-cards', 'end', 'damage')).toBe('feature');
    expect(section('transformations', 'feed', 'attack')).toBe('feature');
    expect(section('classes', 'build-on-companion', 'companion')).toBe('feature');
    expect(section('ancestries', 'charge', 'trait:Agility')).toBe('other');
    expect(section('domain-cards', 'hope', 'trait')).toBe('other');
  });

  it.each([
    ['Relaxing Song', 'heal', 'Within Close range: clear 1 HP', 'hp', 'clear', 1],
    ['Heartbreaking Song', 'hope', 'Within Close range: gain 1 Hope', 'hope', 'gain', 1],
    ['Rally', 'stress', 'Clear 1 Stress', 'stress', 'clear', 1],
    ['Rousing Speech', 'stress', 'Clear 2 Stress', 'stress', 'clear', 2],
  ] as const)('renders clickable %s claims on action-used chat cards', async (song, id, label, resource, op, amount) => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const message: ChatMessage = {
      id: 7, ts: 100, fromId: 'bard-player', from: 'Bard', text: `ACTION USED\n${song}\nBard`,
      actionBenefits: { sessionId: 'session', actorIds: ['a'], claimedBy: [],
        options: [{ id, label, steps: [{ op, resource, amount }] }] },
    };
    const { host } = hostFor({ a: character('Ally', undefined) });
    const supported = { ...host, playerId: 'ally-player', supportsPartyFeatures: () => true, sessionId: () => 'session' };
    const render = (playerId: string) => renderLogEntry({ kind: 'chat', m: message }, playerId, undefined, undefined,
      m => rollButtons(m, { ...supported, playerId })) as unknown as FakeElement;
    const card = render('ally-player');
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(card.className).toContain('action-report');
    expect(card.queryAll('button').map(button => button.text)).toEqual([label]);
    expect(render('bard-player').queryAll('button')).toHaveLength(0);
    await card.queryAll('button')[0].click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ actorId: 'a', benefitId: id, roll: { id: 7, ts: 100 } });
    expect(card.queryAll('button')).toHaveLength(0);
    const updated = render('ally-player');
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(updated.queryAll('button')).toHaveLength(0);
  });

  it('renders performance claims on plain chat messages without requiring a parsed action report', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const message: ChatMessage = { id: 8, ts: 100, fromId: 'bard-player', from: 'Bard', text: 'Song',
      actionBenefits: { sessionId: 'session', actorIds: ['a'], claimedBy: [],
        options: [{ id: 'heal', label: 'Clear 1 HP', steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] } };
    const { host } = hostFor({ a: character('Ally', undefined) });
    const card = renderLogEntry({ kind: 'chat', m: message }, 'ally-player', undefined, undefined,
      m => rollButtons(m, { ...host, playerId: 'ally-player', supportsPartyFeatures: () => true, sessionId: () => 'session' })) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(card.queryAll('button').map(button => button.text)).toEqual(['Clear 1 HP']);
  });

  it('renders paid Bloodbath benefits on the roll and rejects unsupported-host controls', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Ally', undefined);
    c.stress.on = c.stress.slots;
    const { host } = hostFor({ a: c });
    const supported = { ...host, playerId: 'ally-player', supportsPartyFeatures: () => true,
      supportsBloodAutomation: () => true, sessionId: () => 'session' };
    const message: RollMessage = { ...original, fromId: 'caster-player', actorId: 'caster',
      actionBenefits: { sessionId: 'session', actorIds: ['a'], claimedBy: [], options: [
        { id: 'heal', label: 'Mark 1 Stress, clear 1 HP', cost: { stress: 1 }, steps: [{ op: 'clear', resource: 'hp', amount: 1 }] },
      ] } };
    const old = rollButtons(message, { ...supported, supportsBloodAutomation: () => false }) as unknown as FakeElement;
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(old.queryAll('button')).toHaveLength(0);
    expect(box.queryAll('button')).toHaveLength(1);
    expect(box.queryAll('button')[0].disabled).toBe(true);
    c.stress.on = 0;
    for (const actions of box.queryAll('div')) for (const refresh of actions.listeners.get('refresh-roll-actions') ?? []) await refresh();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(false);
    await box.queryAll('button')[0].click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ actorId: 'a', benefitId: 'heal', roll: { id: original.id, ts: original.ts } });
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('shows Sanguine Feast refunds only for the original actor, even with shared ownership', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ a: character('Caster', undefined), b: character('Other', undefined) });
    const box = rollButtons({ id: 8, ts: 100, fromId: 'caster-player', from: 'Caster', actorId: 'a', text: 'Sanguine Feast',
      actionBenefits: { sessionId: 'session', actorIds: ['a', 'b'], claimedBy: [], allowSourceOwner: true, options: [
        { id: 'refund', label: 'Target died: recover 2 HP', sourceOnly: true, steps: [{ op: 'clear', resource: 'hp', amount: 2 }] },
      ] } }, { ...host, playerId: 'caster-player', supportsPartyFeatures: () => true, supportsBloodAutomation: () => true,
      sessionId: () => 'session' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map(button => button.text)).toEqual(['Target died: recover 2 HP']);
  });

  it('offers performance claims to eligible allies once per player, not once per actor or option', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const message: ChatMessage = { id: 7, ts: 100, fromId: 'bard-player', from: 'Bard', text: 'ACTION USED\nRally\nBard',
      actionBenefits: { sessionId: 'session', actorIds: ['a', 'b'], claimedBy: [], options: [
        { id: 'hope', label: 'Gain Hope', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] },
        { id: 'stress', label: 'Clear Stress', steps: [{ op: 'clear', resource: 'stress', amount: 1 }] },
      ] } };
    const { host } = hostFor({ a: character('First', undefined), b: character('Second', undefined), c: character('Ineligible', undefined) });
    const supported = { ...host, playerId: 'ally-player', supportsPartyFeatures: () => true, sessionId: () => 'session' };
    expect(rollButtons(message, { ...supported, supportsPartyFeatures: () => false })).toBeNull();
    expect(rollButtons(message, { ...supported, sessionId: () => 'old' })).toBeNull();
    expect(rollButtons(message, { ...supported, playerId: 'bard-player' })).toBeNull();
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(4);
    await box.queryAll('button')[0].click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toMatchObject({ actorId: 'a', benefitId: 'hope', roll: { id: 7, ts: 100 } });
    expect(box.queryAll('button')).toHaveLength(0);
    expect(message.actionBenefits!.claimedBy).toEqual(['ally-player']);
  });

  it('opens the throwing allies own Cannonball action and hides exclusive claims for everyone after acceptance', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 204 })));
    const message: ChatMessage = { id: 8, ts: 100, fromId: 'player', from: 'Druid', text: 'Cannonball',
      actionBenefits: { sessionId: 'session', actorIds: ['a'], claimedBy: [], allowSourceOwner: true,
        options: [{ id: 'strength', label: 'Throw with Strength', steps: [], exclusiveClaim: true, featureAction: { name: 'Cannonball Throw', id: 'attack' } }] } };
    const { host } = hostFor({ a: character('Thrower', undefined) });
    const sheet: RollButtonSheet = (await host.sheet('a'))!;
    const featureAction = vi.fn().mockReturnValue(true);
    const refresh = vi.fn().mockResolvedValue(undefined);
    sheet.bus.featureAction = featureAction;
    const supported = { ...host, playerId: 'player', supportsPartyFeatures: () => true, sessionId: () => 'session',
      sheet: async () => ({ ...sheet, save: Object.assign(sheet.save, { refresh }) }) };
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(1);
    await box.queryAll('button')[0].click();
    expect(refresh).toHaveBeenCalledOnce();
    expect(featureAction).toHaveBeenCalledWith('Cannonball Throw', 'attack');
    const other = rollButtons(message, { ...supported, playerId: 'another-player' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(other.queryAll('button')).toHaveLength(0);
  });

  it('retains performance claims and displays errors when the host rejects a claim', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: 'Nothing to clear' }), { status: 400 })));
    const message: ChatMessage = { id: 8, ts: 100, fromId: 'bard-player', from: 'Bard', text: 'Song',
      actionBenefits: { sessionId: 'session', actorIds: ['a'], claimedBy: [],
        options: [{ id: 'heal', label: 'Clear HP', steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] } };
    const { host } = hostFor({ a: character('Ally', undefined) });
    const box = rollButtons(message, { ...host, playerId: 'ally-player', supportsPartyFeatures: () => true, sessionId: () => 'session' }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button')[0].click();
    expect(host.toast).toHaveBeenCalledWith('Nothing to clear');
    expect(message.actionBenefits!.claimedBy).toEqual([]);
    expect(box.queryAll('button')[0].disabled).toBe(false);
  });

  it('offers sender-only pending Risk recovery and flushes before the idempotent claim', async () => {
    const body = new FakeElement('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new FakeElement(tag) });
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
    const supported = { ...host, playerId: original.fromId, supportsDeathMoveOptions: () => true,
      sheet: async () => ({ ...sheet!, save: Object.assign(() => {}, { flush: async () => { order.push('flush'); } }) }) };
    expect(rollContext(message)).toBeNull();
    expect(rollButtons(message, { ...supported, playerId: 'other' })).toBeNull();
    expect(rollButtons(message, { ...supported, supportsDeathMoveOptions: () => false })).toBeNull();
    const box = rollButtons(message, supported) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map(b => b.text)).toEqual(['Apply recovery']);
    await box.queryAll('button')[0].click();
    const inputs = body.queryAll('input');
    inputs[0].value = '2';
    inputs[2].value = '2';
    await body.queryAll('button').find(b => b.text === 'Apply recovery')!.click();
    expect(order).toEqual(['flush', 'claim']);
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ actorId: 'actor-b', roll: { id: 21, ts: 1000 }, hp: 2, stress: 2 });
    expect(message.deathResult!.claimed).toBe(true);
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('requires permanent-cost confirmation before undying conversion and hides stale pending claims', async () => {
    const body = new FakeElement('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    c.hp = { on: 6, slots: 6, total: 12 };
    c.pendingDeathRoll = { id: 21, ts: 1000 };
    const message: RollMessage = { ...original, kind: 'dice', deathMove: 'risk',
      deathResult: { outcome: 'fear', hope: 3, fear: 9, adjustedHope: 3, bonus: 0, budget: 3, claimed: false, undying: true } };
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons(message, { ...host, playerId: original.fromId, supportsDeathMoveOptions: () => true }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button')[0].click();
    expect(fetch).not.toHaveBeenCalled();
    await body.queryAll('button').find(b => b.text === "Confirm Won't Stay Dead")!.click();
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ actorId: 'actor-b', roll: { id: 21, ts: 1000 }, undying: true });
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map(b => b.text)).toEqual(['Apply recovery']);
    c.pendingDeathRoll = undefined;
    for (const callback of box.listeners.get('refresh-roll-actions') ?? []) await callback();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(0);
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
    const request = rerollRequest({ ...original, source: 'reaction,trait:Agility' }, {
      key: 'test', source: 'Reroll', automation: {}, trigger: { id: 'reroll', label: 'Reroll', on: 'duality', reroll },
    });
    expect(request?.source?.split(',')).toContain('reaction');
    expect(request?.source?.split(',')).not.toContain('action');
  });
  it('automatically sizes trigger-added reroll dice from the rolling character', () => {
    const cards: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
    const consumables: CompendiumFile = JSON.parse(v1CatalogText('consumables'));
    const runic = cards.entries.find(entry => entry.name === 'Runic Adrenaline')!;
    const lightheaded = consumables.entries.find(entry => entry.name === 'Phantom Fern Shoots')!
      .automation!.actions![0].steps![0].effect!;
    const c = character('Bob', undefined);
    c.loadout.push({ name: runic.name, domain: runic.domain!, type: 'Ability', level: runic.level!,
      recall: runic.recall!, text: runic.text!, automation: structuredClone(runic.automation) });
    c.hp.on = 1;
    c.effects.push({ ...structuredClone(lightheaded), id: 'lightheaded' });
    const advantage = { key: 'feat:Retry', source: 'Retry', automation: {},
      trigger: { id: 'adv', label: 'Retry', on: 'duality', reroll: 'duality' as const, advantage: true } };
    const disadvantage = { key: 'weapon:Rebounding', source: 'Rebounding', automation: {},
      trigger: { id: 'dis', label: 'Retry', on: 'attack', reroll: 'duality' as const, disadvantage: true } };
    for (const source of ['action,trait:Agility', 'reaction,trait:Agility']) {
      const request = rerollRequest({ ...original, source }, advantage, undefined, c)!;
      expect(request.expression).toBe('2d12+2+1d8');
      expect(request.contributions?.at(-1)).toEqual({ label: 'Advantage - Retry', expression: '1d8' });
    }
    const penalty = rerollRequest(original, disadvantage, undefined, c)!;
    expect(penalty.expression).toBe('2d12+2-1d8');
    expect(penalty.contributions?.at(-1)).toEqual({ label: 'Disadvantage - Rebounding', expression: '-1d8' });
    c.hp.on = 0;
    c.effects = [];
    expect(rerollRequest(original, advantage, undefined, c)?.expression).toBe('2d12+2+1d6');
    expect(rerollRequest(original, disadvantage, undefined, c)?.expression).toBe('2d12+2-1d6');
    c.hp.on = 1;
    c.vault.push(...c.loadout.splice(0));
    expect(rerollRequest(original, advantage, undefined, c)?.expression).toBe('2d12+2+1d6');
  });

  it('uses the rolling sheet after paying a chat feature to size a reroll die', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const cards: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
    const runic = cards.entries.find(entry => entry.name === 'Runic Adrenaline')!;
    const c = character('Bob', { name: 'Retry', automation: { rollTriggers: [
      { id: 'adv', label: 'Retry with advantage', on: 'action', reroll: 'duality', advantage: true, cost: { hp: 1 } },
    ] } });
    c.features[0].source = 'Class feature - Warlock';
    c.loadout.push({ name: runic.name, domain: runic.domain!, type: 'Ability', level: runic.level!,
      recall: runic.recall!, text: runic.text!, automation: structuredClone(runic.automation) });
    const { host, sent } = hostFor({ 'actor-b': c });
    const sheet = (await host.sheet('actor-b'))!;
    const action = vi.fn(async () => { c.hp.on += 1; });
    const save = Object.assign(() => {}, { flush: async () => {}, action });
    const box = rollButtons(original, { ...host, playerId: original.fromId,
      sheet: async id => id === 'actor-b' ? { ...sheet, save } : undefined }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find(button => button.text.startsWith('Retry with advantage'))!.click();
    expect(action).toHaveBeenCalledOnce();
    expect(c.hp.on).toBe(1);
    expect(host.toast).not.toHaveBeenCalled();
    expect(sent[0]).toMatchObject({ expression: '2d12+2+1d8',
      contributions: expect.arrayContaining([{ label: 'Advantage - Retry', expression: '1d8' }]) });
    expect(sheet.bus.sent.get((sent[0] as RollRequest).ref!)?.request).toBe(sent[0]);
  });

  it('does not pay for an added-die reroll if the rolling sheet is unavailable', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Helper', { name: 'Retry', automation: { rollTriggers: [
      { id: 'adv', label: 'Retry with advantage', on: 'action', audience: 'ally', reroll: 'duality', advantage: true },
    ] } });
    const { host, sent } = hostFor({ 'actor-a': c });
    const sheet = (await host.sheet('actor-a'))!;
    const action = vi.fn(async () => {});
    const save = Object.assign(() => {}, { flush: async () => {}, action });
    const box = rollButtons(original, { ...host, playerId: 'player-a',
      sheet: async id => id === 'actor-a' ? { ...sheet, save } : undefined }) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find(button => button.text === 'Retry with advantage')!.click();
    expect(action).not.toHaveBeenCalled();
    expect(sent).toHaveLength(0);
    expect(host.toast).toHaveBeenCalledWith("The rolling character's sheet is unavailable. Ask its player to make the reroll.");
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
    const trigger = { key: 'test', source: 'Reroll', automation: {},
      trigger: { id: 'reroll', label: 'Reroll', on: 'action', reroll: 'duality' as const } };
    const request = rerollRequest(message, trigger);
    expect(request?.expression).toBe('1d12+1d12+3');
    expect(request?.contributions?.map(part => part.label)).toEqual(['Hope die', 'Fear die', 'Agility']);
    expect(request?.source).toBe('action,reroll');
    const live = rerollRequest(message, trigger, { label: 'Roll', expression: '2d12+3+2', helpAdvantage: true,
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
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const sheet = await host.sheet('actor-b');
    const damage = vi.fn(() => true);
    const box = rollButtons({ ...original, source: 'attack,action', weapon: 'Dagger', rolls: [...rolls] },
      { ...host, sheet: async () => ({ ...sheet!, bus: { damage } }) } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button').find((b) => b.text === 'Damage')!.click();
    expect(damage).toHaveBeenCalledWith('Dagger', critical, fear, 0, undefined, undefined, critical ? 'critical' : 'fear');
  });

  it('offers damage reactions on single-die damage, without Duality rewards or triggers', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', { name: 'Death Strike', automation: { rollTriggers: [
      { id: 'use', label: 'Death Strike', on: 'damage', cost: { stress: 1 } },
      { id: 'duality', label: 'Not for damage', on: 'duality' },
    ] } });
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, kind: undefined, source: 'damage', expression: '1d8', rolls: [5], total: 5, rewardClaimed: false },
      { ...host, playerId: original.fromId, supportsRollRewards: () => true } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').map((b) => b.text)).toEqual(['Death Strike (1 Stress)']);
    await box.queryAll('button')[0].click();
    expect(JSON.parse(String(fetch.mock.calls[0][1]?.body))).toEqual({
      actorId: 'actor-b', key: 'feat:Death Strike', actionId: 'use', roll: { id: original.id, ts: original.ts },
    });
  });

  it('disables poison reactions without tokens and filters out attacks without a weapon', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', { name: 'Toxic Concoctions', automation: {
      resources: [{ id: 'poison', label: 'Poison tokens', initial: 0 }],
      rollTriggers: [{ id: 'poison', label: 'Afflict with poison', on: 'attack', weaponAttack: true, cost: { poison: 1 } }],
    } });
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, source: 'attack,action', weapon: 'Dagger' }, host as never) as unknown as FakeElement;
    const unarmed = rollButtons({ ...original, source: 'attack,action' }, host as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(unarmed.queryAll('button')).toHaveLength(0);
    expect(box.queryAll('button').find((b) => b.text.startsWith('Afflict'))?.disabled).toBe(true);
    c.resources!.poison = 1;
    for (const refresh of box.listeners.get('refresh-roll-actions') ?? []) await refresh();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button').find((b) => b.text.startsWith('Afflict'))?.disabled).toBe(false);
  });

  it('uses a styled Feed popup with inline validation, cancellation, retry and single submission', async () => {
    const body = new FakeElement('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn()
      .mockResolvedValueOnce(new Response(JSON.stringify({ error: 'Could not save Feed' }), { status: 500 }))
      .mockResolvedValueOnce(new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', { name: 'Feed', automation: { rollTriggers: [{
      id: 'feed', label: 'Feed', on: 'attack', weapon: 'Fangs', cost: { stress: 1 },
      description: 'Use only after a successful Fangs attack against a creature that can bleed.',
      tokenGain: { resource: 'feedTokens', max: 6 },
    }] } });
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, source: 'attack,action', weapon: 'Fangs' }, host as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const feed = box.queryAll('button').find((b) => b.text.startsWith('Feed'))!;
    await feed.click();
    let dialog = body.queryAll('dialog')[0];
    expect(dialog.open).toBe(true);
    expect(dialog.className).toBe('dh dh-rolldlg');
    expect(dialog.text).toContain('creature that can bleed');
    expect(fetch).not.toHaveBeenCalled();
    await dialog.queryAll('button')[0].click();
    expect(dialog.removed).toBe(true);
    expect(feed.disabled).toBe(false);
    expect(fetch).not.toHaveBeenCalled();
    await feed.click();
    dialog = body.queryAll('dialog')[1];
    const amount = dialog.queryAll('input')[0];
    const confirm = dialog.queryAll('button')[1];
    for (const invalid of ['', '0', '7', '1.5']) {
      amount.value = invalid;
      await confirm.click();
      expect(dialog.text).toContain('Enter a whole number from 1 to 6.');
      expect(fetch).not.toHaveBeenCalled();
    }
    amount.value = '3';
    await confirm.click();
    expect(dialog.text).toContain('Could not save Feed');
    expect(dialog.open).toBe(true);
    expect(amount.value).toBe('3');
    expect(confirm.disabled).toBe(false);
    await Promise.all([confirm.click(), confirm.click()]);
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(JSON.parse(String(fetch.mock.calls[1][1]?.body))).toEqual({
      actorId: 'actor-b', key: 'feat:Feed', actionId: 'feed', roll: { id: original.id, ts: original.ts }, amount: 3,
    });
    expect(dialog.removed).toBe(true);
    expect(c.stress.on).toBe(2);
    expect(host.toast).not.toHaveBeenCalled();
  });

  it('offers Oasis on another players rest and sends exactly the selected die to the host', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Dune', { name: 'Oasis', automation: { restReroll: true, uses: { max: 1, per: 'rest' } } });
    const fetch = vi.fn(async (_input: string, _init?: RequestInit) => {
      c.usage['feat:Oasis'] = { used: 1, per: 'rest' };
      return { ok: true, status: 200 };
    });
    vi.stubGlobal('fetch', fetch);
    const { host } = hostFor({ 'actor-a': c });
    const box = rollButtons({
      id: 33, ts: 1200, fromId: 'player-b', from: 'Bob', actorId: 'actor-b',
      text: 'SHORT REST\nBob\nRecovery',
      restDice: [
        { line: 0, expression: '1d4+1', value: 2 },
        { line: 1, expression: '1d4+1', value: 3, resource: 'stress' },
      ],
    }, host as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(2);
    expect(box.queryAll('button')[1].text).toBe('Oasis: reroll Stress 1d4+1');
    await box.queryAll('button')[1].click();
    expect(JSON.parse(fetch.mock.calls[0][1]!.body as string)).toEqual({
      actorId: 'actor-a', key: 'feat:Oasis', actionId: 'reroll', roll: { id: 33, ts: 1200 }, restDie: 1,
    });
    expect(box.queryAll('button')).toHaveLength(0);
    expect(box.hidden).toBe(true);
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('shares Oasis usage across reports and restores buttons after either kind of rest', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Dune', { name: 'Oasis', automation: { restReroll: true, uses: { max: 1, per: 'rest' } } });
    const { host } = hostFor({ 'actor-a': c });
    const boxes = [33, 34].map(id => rollButtons({
      id, ts: 1200, fromId: 'player-b', from: 'Bob', actorId: `ally-${id}`,
      text: 'SHORT REST\nBob\nRecovery',
      restDice: [{ line: 0, expression: '1d4+1', value: 2, resource: 'hp' }],
    }, host as never) as unknown as FakeElement);
    const refresh = async () => {
      for (const box of boxes) for (const listener of box.listeners.get('refresh-roll-actions') ?? []) await listener();
      await new Promise(resolve => setTimeout(resolve, 0));
    };
    await refresh();
    expect(boxes.every(box => box.queryAll('button').length === 1)).toBe(true);
    for (const kind of ['short', 'long'] as const) {
      c.usage['feat:Oasis'] = { used: 1, per: 'rest' };
      await refresh();
      expect(boxes.every(box => box.hidden && box.queryAll('button').length === 0)).toBe(true);
      applyRest(c, kind);
      await refresh();
      expect(boxes.every(box => !box.hidden && box.queryAll('button').length === 1)).toBe(true);
    }
  });

  it('does not consume Oasis or hide its buttons when the host rejects the reroll', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: 'Could not save' }), { status: 500 })));
    const c = character('Dune', { name: 'Oasis', automation: { restReroll: true, uses: { max: 1, per: 'rest' } } });
    const { host } = hostFor({ 'actor-a': c });
    const box = rollButtons({
      id: 33, ts: 1200, fromId: 'player-b', from: 'Bob', actorId: 'ally',
      text: 'SHORT REST\nBob\nRecovery',
      restDice: [{ line: 0, expression: '1d4+1', value: 2, resource: 'stress' }],
    }, host as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.queryAll('button')[0].click();
    expect(host.toast).toHaveBeenCalledWith('Could not save');
    expect(c.usage['feat:Oasis']).toBeUndefined();
    expect(box.queryAll('button')[0].disabled).toBe(false);
  });

  it('claims a Hope reward once through the host without locally granting Hope', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn(async (_input: string, _init?: RequestInit) => ({ ok: true, status: 200 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, rolls: [9, 3], rewardClaimed: false }, {
      ...host, playerId: 'player-b', supportsRollRewards: () => true,
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const reward = box.queryAll('button')[0];
    expect(reward.text).toBe('Gain 1 Hope');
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
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-b': character('Bob', undefined) });
    const box = rollButtons({ ...original, source: 'trait:Agility,reaction', rolls: [hope, fear], rewardClaimed: false }, {
      ...host, playerId: 'player-b', supportsRollRewards: () => true,
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('offers critical recovery at capped Hope only when Stress is marked, and refreshes after resource edits', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    c.hope.on = c.hope.slots;
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, rolls: [8, 8], rewardClaimed: false }, {
      ...host, playerId: 'player-b', supportsRollRewards: () => true,
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].text).toBe('Gain 1 Hope / Clear 1 Stress');
    expect(box.queryAll('button')[0].disabled).toBe(false);
    c.stress.on = 0;
    for (const listener of box.listeners.get('refresh-roll-actions') ?? []) await listener();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(true);
  });

  it('reports a failed claim and allows retry without changing resources or consuming the reward', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: 'Could not save reward' }), { status: 500 }));
    vi.stubGlobal('fetch', fetch);
    const c = character('Bob', undefined);
    const { host } = hostFor({ 'actor-b': c });
    const roll = { ...original, rolls: [9, 3], rewardClaimed: false };
    const box = rollButtons(roll, {
      ...host, playerId: 'player-b', supportsRollRewards: () => true,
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
    ['Fear', [3, 9], false, 'player-b', true],
    ['already claimed', [9, 3], true, 'player-b', true],
    ['legacy roll', [9, 3], undefined, 'player-b', true],
    ['other roller', [9, 3], false, 'player-a', true],
    ['older host', [9, 3], false, 'player-b', false],
  ] as const)('does not offer reward for %s', async (_name, rolls, rewardClaimed, playerId, supported) => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const { host } = hostFor({ 'actor-b': character('Bob', undefined) });
    const box = rollButtons({ ...original, rolls: [...rolls], rewardClaimed }, {
      ...host, playerId, supportsRollRewards: () => supported,
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')).toHaveLength(0);
  });

  it('offers converted Hope rewards and disables capped Hope until a resource refresh', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const c = character('Bob', undefined);
    c.hope.on = c.hope.slots;
    const { host } = hostFor({ 'actor-b': c });
    const box = rollButtons({ ...original, outcome: 'hope', rewardClaimed: false }, {
      ...host, playerId: 'player-b', supportsRollRewards: () => true,
    } as never) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(true);
    c.hope.on--;
    for (const listener of box.listeners.get('refresh-roll-actions') ?? []) await listener();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(box.queryAll('button')[0].disabled).toBe(false);
  });

  it('shows an ally-only feature on another player’s Fear action and sends one host action without local duplicate logging', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const fetch = vi.fn(async (_input: string, _init?: RequestInit) => ({ ok: true, status: 200 }));
    vi.stubGlobal('fetch', fetch);
    const source = character('Alice', {
      name: 'Hallowed Aura',
      automation: { rollTriggers: [{
        id: 'hope', label: 'Change Fear into Hope', on: 'action', when: 'fear',
        outcome: 'hope', audience: 'ally',
      }] },
    });
    const rolled = character('Bob', undefined);
    const { host, logged, sent } = hostFor({ 'actor-a': source, 'actor-b': rolled });
    const box = rollButtons(original, host as never) as unknown as FakeElement;
    await new Promise((resolve) => setTimeout(resolve, 0));
    const buttons = box.queryAll('button');
    expect(buttons).toHaveLength(1);
    expect(buttons[0].text).toBe('Change Fear into Hope');
    await buttons[0].click();
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(JSON.parse(String(fetch.mock.calls[0][1]?.body))).toEqual({
      actorId: 'actor-a', key: 'feat:Hallowed Aura', actionId: 'hope',
      roll: { id: 21, ts: 1000 },
    });
    expect(sent).toHaveLength(0);
    expect(logged).toHaveLength(0);
  });

  it('reconstructs a reroll from a persisted roll card and does not create a second feature log', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    vi.stubGlobal('fetch', vi.fn(async (_input: string, _init?: RequestInit) => new Response(null, { status: 204 })));
    const roller = character('Bob', {
      name: 'Luckbender',
      automation: { rollTriggers: [{
        id: 'reroll', label: 'Luckbender reroll', on: 'action', audience: 'any', reroll: 'duality',
      }] },
    });
    const { host, logged, sent } = hostFor({ 'actor-b': roller });
    const box = rollButtons(original, host as never) as unknown as FakeElement;
    await new Promise((resolve) => setTimeout(resolve, 0));
    const buttons = box.queryAll('button');
    expect(buttons).toHaveLength(1);
    await buttons[0].click();
    expect(sent).toHaveLength(1);
    expect(sent[0]).toMatchObject({
      actorId: 'actor-b',
      kind: 'duality',
      expression: '2d12+2',
      contributions: [
        { label: 'Hope', expression: '1d12' },
        { label: 'Fear', expression: '1d12' },
        { label: 'Modifier', expression: '+2' },
      ],
    });
    expect(logged).toHaveLength(0);
  });

  it('does not offer an outcome conversion for Hope or a critical roll', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
    const source = character('Alice', {
      name: 'Aura',
      automation: { rollTriggers: [{
        id: 'hope', label: 'Convert to Hope', on: 'action', outcome: 'hope', audience: 'any',
      }] },
    });
    const { host } = hostFor({ 'actor-a': source });
    for (const rolls of [[9, 3], [8, 8]]) {
      const box = rollButtons({ ...original, actorId: 'actor-b', rolls }, host as never) as unknown as FakeElement;
      await new Promise((resolve) => setTimeout(resolve, 0));
      expect(box.queryAll('button')).toHaveLength(0);
    }
  });

  it('offers a player reaction button that opens the character reaction roll without a Difficulty', async () => {
    vi.stubGlobal('document', { createElement: (tag: string) => new FakeElement(tag) });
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
      expect(button.text).toBe('Roll Agility Reaction');
      await button.click();
      expect(reactionRoll).toHaveBeenLastCalledWith('Agility', 'Agility');
      expect(prompt).not.toHaveProperty('difficulty');
    }
  });
});
