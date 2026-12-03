// Task R3 follow-up: live-catalog counterparts of the DOM tests in domain-card-view, sorcerer-view and witch-view that read the
// pre-R3 v1 catalogs (those keep testing the v1 engine). Here the same entries come from the maintained catalogs as served, where
// R3 rewrote them as v2 `rules`, and the same user-visible behaviour is checked through the v2 sheet: v2 rows fill
// asynchronously (`settle`), v2 uses and state live in `c.automationState`, and v2 costs reach the host through `onV2Commit`.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText } from '../catalog-fixtures';
import type { Operation } from '../automation-v2/runtime';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import { sourceInstances, syncAutomationState } from './automation-state';
import type { CardPreferences } from './card-preferences';
import { cardFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import type { ActiveEffect } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const live = (name: string): CompendiumFile => JSON.parse(liveCatalogText(name));
const entry = (file: string, id: string) => {
  const found = live(file).entries.find(item => item.id === id);
  if (!found) throw new Error(`Missing ${id} in ${file}`);
  return found;
};
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

type Commit = ReturnType<typeof vi.fn<(request: V2CommitRequest) => Promise<boolean>>>;
/** The operations of every committed request, one list per request. */
const committed = (commit: Commit): Operation[][] => commit.mock.calls.map(([request]) => request.runs.flatMap(run => run.result.operations));
const trackOf = (op: Operation) => (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track;

/**
 * A commit stub that applies what the host would to the parts of the sheet these tests read: Hope/Stress spends and source
 * counter uses (into `c.automationState`, keyed by the source instance).
 */
function hostCommit(c: CharacterSheet): Commit {
  return vi.fn(async (request: V2CommitRequest) => {
    for (const op of request.runs.flatMap(run => run.result.operations)) {
      if (op.type === 'spend' && trackOf(op) === 'hope' && typeof op.after === 'number') c.hope.on = op.after;
      if (op.type === 'spend' && trackOf(op) === 'stress' && typeof op.after === 'number') c.stress.on = op.after;
      if (op.type === 'use' && typeof op.source === 'string' && typeof op.counter === 'string' && typeof op.used === 'number') {
        const instance = sourceInstances(c).find(item => item.key === op.source)!;
        const rule = (instance.automation as { rules: Array<{ steps: Array<{ type: string; id?: string; per?: string }> }> }).rules
          .flatMap(item => item.steps).find(step => step.type === 'counter' && step.id === op.counter)!;
        c.automationState ??= { version: 1, sources: {} };
        const record = c.automationState.sources[op.source] ??= { source: { kind: instance.kind, name: instance.name } };
        record.counters = { ...record.counters, [op.counter]: { used: op.used, per: rule.per as never } };
      }
    }
    return true;
  });
}

function caster(): CharacterSheet {
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.hope.on = 4;
  return c;
}

async function openCards(root: FakeElement): Promise<void> {
  await settle();
  await root.buttons('Domain Cards')[0].click();
  await settle();
}

describe('Domain cards from the live catalog', () => {
  // Tempest's three casts are card-level v2 actions ("Blizzard: Spellcast roll", ...) with `hideProseControls`; `dcard` renders
  // a v2 grimoire's own action row (R3 fix), since `spellBlock` hides each spell's plain "Spellcast roll" button.
  it.each(['card', 'list'] as const)('shows the shared Tempest instructions and three Spellcast controls in %s view', async view => {
    const { body } = installFakeDom();
    const tempest = entry('domain-cards', 'tempest');
    expect(isV2(tempest.automation)).toBe(true);
    const c = caster();
    c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
    c.loadout = [cardFrom(tempest, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    const cardPreferences: CardPreferences = {
      subscribe(listener) { listener({ view, pending: false, error: '' }); },
      load: async () => {},
      save: async () => {},
    };
    const commit = hostCommit(c);
    // The sheet bus (always present in live play) carries v2 requested rolls into the roll dialog.
    const root = renderSheetView({ character: c, cardPreferences, bus: new SheetBus(), onRoll: request => { requests.push(request); return true; },
      onV2Commit: commit }) as unknown as FakeElement;
    await openCards(root);
    const card = view === 'card' ? root.querySelector('div.dcard')! : root.querySelectorAll('details')[0];
    const sections = card.querySelectorAll('div.dspell');
    expect(sections).toHaveLength(3);
    expect(card.text()).toContain('Choose one of the following tempests');
    expect(card.text()).toContain('until the GM spends a Fear on their turn to end this spell');
    expect(card.text().indexOf('Choose one')).toBeLessThan(card.text().indexOf('Blizzard'));
    // One cast control per tempest: v1's plain "Spellcast roll" in each spell, or the v2 action ("Blizzard: Spellcast roll").
    const casts = card.buttons().filter(button => /Spellcast roll$/.test(button.text()));
    expect(casts).toHaveLength(3);
    for (const [index, name] of ['Blizzard', 'Hurricane', 'Sandstorm'].entries()) {
      const cast = casts.find(button => sections[index].contains(button) || button.text().startsWith(`${name}:`))!;
      expect(cast.disabled).toBe(false);
      void cast.click();
      await settle();
      await body.buttons('Roll to chat').at(-1)!.click();
      await settle();
      expect(requests.at(-1)?.label).toContain(name);
      // v2: the roll's source is the card (Tempest), and the cast is identified by its action (the rule's requestRoll
      // `action`), where v1 named the spell as the source.
      expect(requests.at(-1)?.rollSource?.name).toBe('Tempest');
      // The card's own after-roll rule (`trigger-<tempest>`, on `source:featureAction:card:Tempest:<tempest>`) offers the damage.
      expect(requests.at(-1)?.source).toContain(`featureAction:card:Tempest:${name.toLowerCase()}`);
    }
  });

  it('shows and refreshes the use counter of Umbral Veil, kept in the automation state', async () => {
    installFakeDom();
    const veil = entry('domain-cards', 'umbral-veil');
    expect(isV2(veil.automation)).toBe(true);
    const c = caster();
    c.loadout = [cardFrom(veil, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const bus = new SheetBus();
    const root = renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: hostCommit(c) }) as unknown as FakeElement;
    await openCards(root);
    expect(root.text()).toContain('1/1 per rest');
    expect(root.buttons('Encase in shadow (1 Stress)')).toHaveLength(1);
    const key = sourceInstances(c).find(instance => instance.name === 'Umbral Veil')!.key;
    // v2 keeps the use in the source's state record (what a host batch writes), not in `c.usage`.
    c.automationState = { version: 1, sources: { [key]: { source: { kind: 'card', name: 'Umbral Veil' }, counters: { source: { used: 1, per: 'rest' } } } } };
    bus.notify(false);
    await settle();
    expect(root.text()).toContain('0/1 per rest');
    expect(root.text()).not.toContain('1/1 per rest');
  });

  it('preselects one Cruel Precision option and the highest current printed trait in weapon damage', async () => {
    const { body } = installFakeDom();
    const cruel = entry('domain-cards', 'cruel-precision');
    expect(isV2(cruel.automation)).toBe(true);
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.loadout = [cardFrom(cruel, c)];
    c.traits.find(trait => trait.name === 'Finesse')!.mod = 2;
    c.traits.find(trait => trait.name === 'Agility')!.mod = 1;
    c.effects.push({ id: 'nimble', name: 'Nimble', kind: 'buff', automation: { rules: [
      { id: 'nimble', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'trait.Agility', value: 3 }] }] } } as unknown as ActiveEffect);
    c.activeWeapons.push({ name: 'Sword', slot: 'Primary', trait: 'Strength', range: 'Melee', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 });
    expect(syncAutomationState(c)).toBeUndefined();
    const rolls: RollRequest[] = [];
    const bus = new SheetBus();
    const commit = hostCommit(c);
    renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: commit });
    await settle();
    // The v2 option rows live in the sheet's roll dialog (opened as the weapon's damage roll), not in `openRollDialog` alone.
    expect(bus.damage?.('Sword')).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const rows = dialog.querySelectorAll('div.dh-roll-option-row').filter(row => row.text().includes('Cruel Precision'));
    expect(rows).toHaveLength(1);
    expect(rows[0].querySelector('input[type="checkbox"]')!.checked).toBe(true);
    const traits = dialog.querySelectorAll('select').find(select => select.ariaLabel === 'Damage bonus trait')!;
    expect(traits.querySelectorAll('option').map(choice => choice.value)).toEqual(['Finesse', 'Agility']);
    expect(traits.value).toBe('Agility');
    traits.value = 'Finesse';
    await traits.dispatch('change');
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(rolls[0].expression).toBe('1d8+2');
    expect(rolls[0].contributions?.some(part => part.label.includes('Cruel Precision') && part.expression === '2')).toBe(true);
    // The option costs nothing, so nothing is committed.
    expect(committed(commit).flat()).toEqual([]);
  });

  it('rolls Arcane Barrage only after a successful send and charges the chosen Hope and the rest use once', async () => {
    const { body } = installFakeDom();
    const book = entry('domain-cards', 'book-of-illiat');
    expect(book.spells!.some(spell => spell.name === 'Arcane Barrage' && isV2(spell.automation))).toBe(true);
    const c = caster();
    c.loadout = [cardFrom(book, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    let connected = false;
    const commit = hostCommit(c);
    const root = renderSheetView({ character: c, onRoll: request => { if (connected) requests.push(request); return connected; },
      onV2Commit: commit }) as unknown as FakeElement;
    await openCards(root);
    expect(root.buttons().map(button => button.text()).filter(text => /Arcane|Telepathy|Recall/.test(text))).toContain('Arcane Barrage');
    void root.buttons('Arcane Barrage')[0].click();
    await settle();
    const dialog = openDialog(body)!;
    const input = dialog.querySelector('input')!;
    expect([input.min, input.max]).toEqual(['1', '4']);
    input.value = '5';
    void dialog.buttons('Spend Hope and roll')[0].click();
    await settle();
    // An invalid amount keeps the dialog open with the error; nothing is rolled or charged.
    expect(openDialog(body)).toBe(dialog);
    expect(dialog.text()).toContain('Enter a whole number from 1 to 4.');
    expect(requests).toHaveLength(0);
    input.value = '3';
    void dialog.buttons('Spend Hope and roll')[0].click();
    await settle();
    // v2 difference: an unsent chat roll closes the amount dialog and offers "Try again" in a notice, instead of leaving the
    // amount dialog open. Nothing is committed.
    const notice = openDialog(body)!;
    expect(notice.text()).toContain('Nothing was spent.');
    expect(commit).not.toHaveBeenCalled();
    expect(c.hope.on).toBe(4);
    connected = true;
    await notice.buttons('Try again')[0].click();
    await settle();
    expect(requests).toHaveLength(1);
    expect(requests[0].expression).toBe('3d6');
    expect(commit).toHaveBeenCalledOnce();
    const key = sourceInstances(c).find(instance => instance.name === 'Arcane Barrage')!.key;
    expect(committed(commit)[0].map(op => [op.type, trackOf(op) ?? op.source, op.amount ?? op.used])).toEqual([['spend', 'hope', 3], ['use', key, 1]]);
    expect(c.hope.on).toBe(1);
    expect(c.automationState!.sources[key].counters!.source).toEqual({ used: 1, per: 'rest' });
    expect(c.usage['card:Book of Illiat/Arcane Barrage']).toBeUndefined();
    expect(root.buttons('Arcane Barrage')[0].disabled).toBe(true);
  });

  it('gives Bloodbath one cast control and commits its Hope and use once, only after the roll was sent', async () => {
    const { body } = installFakeDom();
    const bloodbath = entry('domain-cards', 'bloodbath');
    expect(isV2(bloodbath.automation)).toBe(true);
    const c = caster();
    c.traits.find(trait => trait.name === 'Knowledge')!.spellcast = true;
    c.loadout = [cardFrom(bloodbath, c)];
    expect(c.loadout[0].spellcast).toBe('Knowledge');
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    let connected = false;
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    // The sheet bus (always present in live play) carries v2 requested rolls into the roll dialog.
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { if (connected) requests.push(request); return connected; },
      onV2Commit: commit, supportsBloodAutomation: () => true, supportsPartyFeatures: () => true }) as unknown as FakeElement;
    await openCards(root);
    expect(root.buttons('Spellcast roll')).toHaveLength(0);
    const cast = root.buttons().filter(button => button.text().startsWith('Bloodbath ('));
    // v2 wording: the button carries its cost like other v2 actions.
    expect(cast.map(button => button.text())).toEqual(['Bloodbath (1 Hope)']);
    void cast[0].click();
    await settle();
    void body.buttons('Roll to chat').at(-1)!.click();
    await settle();
    expect(openDialog(body)!.text()).toContain('nothing was applied');
    expect(commit).not.toHaveBeenCalled();
    await openDialog(body)!.buttons('OK')[0].click();
    connected = true;
    void root.buttons('Bloodbath (1 Hope)')[0].click();
    await settle();
    void body.buttons('Roll to chat').at(-1)!.click();
    await settle();
    expect(requests).toHaveLength(1);
    expect(requests[0].source).toContain('featureAction:card:Bloodbath:use');
    expect(requests[0].source).toContain('spellcast');
    // The browser changes nothing itself; the single commit carries the one Hope and the rest use.
    expect(c.hope.on).toBe(4);
    expect(c.usage['card:Bloodbath']).toBeUndefined();
    expect(committed(commit)).toEqual([[
      expect.objectContaining({ type: 'spend', amount: 1, resource: { resource: { actor: 'self', track: 'hope' } } }),
      expect.objectContaining({ type: 'use', counter: 'source', used: 1 }),
    ]]);
  });

  it('does not spend Hope or a rest use when Arcane Barrage is canceled', async () => {
    const { body } = installFakeDom();
    const c = caster();
    c.loadout = [cardFrom(entry('domain-cards', 'book-of-illiat'), c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const onRoll = vi.fn(() => true);
    const commit = hostCommit(c);
    const root = renderSheetView({ character: c, onRoll, onV2Commit: commit }) as unknown as FakeElement;
    await openCards(root);
    void root.buttons('Arcane Barrage')[0].click();
    await settle();
    const dialog = openDialog(body)!;
    await dialog.buttons('Cancel')[0].click();
    await settle();
    expect(dialog.open).toBe(false);
    expect(openDialog(body)).toBeUndefined();
    expect(c.hope.on).toBe(4);
    expect(commit).not.toHaveBeenCalled();
    expect(c.automationState).toBeUndefined();
    expect(onRoll).not.toHaveBeenCalled();
    expect(root.buttons('Arcane Barrage')[0].disabled).toBe(false);
  });

  it('allows Banish difficulty to be adjusted and cleared on the card', async () => {
    installFakeDom();
    const banish = entry('domain-cards', 'banish');
    expect(isV2(banish.automation)).toBe(true);
    const c = caster();
    c.loadout = [{ ...cardFrom(banish, c), banishDifficulty: 18 }];
    // The saved v1 field moves into the card's v2 state on load.
    expect(syncAutomationState(c)).toBeUndefined();
    const key = sourceInstances(c).find(instance => instance.name === 'Banish')!.key;
    expect(c.automationState!.sources[key].state).toEqual({ banishDifficulty: 18 });
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const root = renderSheetView({ character: c, onRoll: () => true, onV2Commit: commit }) as unknown as FakeElement;
    await openCards(root);
    const inputs = root.querySelectorAll('input').filter(element => element.ariaLabel === 'Banish difficulty');
    expect(inputs).toHaveLength(1);
    const input = inputs[0];
    expect(input.value).toBe('18');
    input.value = '17';
    await input.dispatch('change');
    await settle();
    input.value = '';
    await input.dispatch('change');
    await settle();
    // v2: each edit commits one setState of the card's state (the host writes it), instead of editing the row field.
    expect(committed(commit)).toEqual([
      [{ type: 'setState', source: key, state: 'banishDifficulty', value: 17 }],
      [{ type: 'setState', source: key, state: 'banishDifficulty', clear: true }],
    ]);
  });
});

describe('Automatic Duality dice from live consumable effects', () => {
  const consumables = live('consumables');
  /** The sheet effect a host stores for the consumable's v2 `applyEffect`. */
  function addConsumableEffect(c: CharacterSheet, name: string): void {
    const found = consumables.entries.find(item => item.name === name)!;
    expect(isV2(found.automation)).toBe(true);
    const step = (found.automation as unknown as { rules: Array<{ steps: Array<{ type: string; effect?: Record<string, unknown> }> }> }).rules[0]
      .steps.find(item => item.type === 'applyEffect')!;
    const { key, name: effectName, kind, duration, stacking, text, automation } = step.effect!;
    c.effects.push({ id: String(key), key, name: effectName, kind, until: duration, stacking, text, automation, params: {} } as never);
  }

  function open(c: CharacterSheet) {
    const { body } = installFakeDom();
    c.mancer = { done: true };
    c.traits.find(trait => trait.name === 'Agility')!.mod = 3;
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { requests.push(request); return true; },
      onV2Commit: commit }) as unknown as FakeElement;
    const roll = async () => {
      await settle();
      await root.querySelectorAll('div.trait').find(trait => trait.text().includes('Agility'))!.click();
      await settle();
      const dialog = body.querySelectorAll('div.dh-rolldlg-backdrop').at(-1)!;
      return { dialog, button: (text: string) => dialog.buttons(text)[0] };
    };
    return { roll, requests, commit };
  }

  it('uses the active Lightheaded disadvantage die without changing advantage', async () => {
    const c = emptyCharacter('Hero');
    addConsumableEffect(c, 'Phantom Fern Shoots');
    const active = open(c);
    let dialog = await active.roll();
    expect(dialog.button('Advantage (+d6)')).toBeDefined();
    await dialog.button('Advantage (+d6)').click();
    await dialog.button('Roll to chat').click();
    await settle();
    dialog = await active.roll();
    await dialog.button('Disadvantage (-d8)').click();
    await dialog.button('Roll to chat').click();
    await settle();
    expect(active.requests.map(request => request.expression)).toEqual(['2d12+1d6+3', '2d12-1d8+3']);
    expect(active.requests[1].contributions).toContainEqual(expect.objectContaining({ label: 'Disadvantage', expression: '-1d8' }));
    c.effects = [];
    const removed = open(c);
    dialog = await removed.roll();
    await dialog.button('Disadvantage (-d6)').click();
    await dialog.button('Roll to chat').click();
    await settle();
    expect(removed.requests.map(request => request.expression)).toEqual(['2d12-1d6+3']);
  });

  it('keeps unrelated situational feature die choices available', async () => {
    const c = emptyCharacter('Hero');
    addConsumableEffect(c, 'Hero’s Powder');
    const ui = open(c);
    const { dialog, button } = await ui.roll();
    const size = dialog.querySelectorAll('select').find(item => item.ariaLabel.includes('Hero’s Powder') && item.ariaLabel.includes('die size'))!;
    expect(size).toBeDefined();
    expect(size.value).toBe('4');
    size.value = '8';
    await size.dispatch('change');
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes('Hero’s Powder'))!;
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    // The standard advantage dice are untouched by the situational die.
    expect(button('Advantage (+d6)')).toBeDefined();
    await button('Roll to chat').click();
    await settle();
    expect(ui.requests).toHaveLength(1);
    expect(ui.requests[0].expression).toBe('2d12+3+1d8');
    // The v2 option ends the effect once it is used: one commit that removes it.
    expect(committed(ui.commit).flat().filter(op => op.type === 'removeEffect')).toHaveLength(1);
  });
});

describe('Witch controls from the live catalog', () => {
  function setup() {
    const { body } = installFakeDom();
    const catalog = live('classes');
    const c = emptyCharacter('Witch');
    c.className = 'Witch';
    c.mancer = { done: true };
    c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
    c.traits.find(t => t.name === 'Knowledge')!.mod = 3;
    c.features = catalog.entries.filter(e => e.id === 'witch' || e.parent === 'Witch')
      .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), source: e.name })));
    expect(c.features.filter(feature => isV2(feature.automation)).map(feature => feature.name))
      .toEqual(expect.arrayContaining(['Walk Between Worlds', 'Commune']));
    return { c, body };
  }

  it('tracks Witch tokens and the lunar die only on their cards, without exposing linked pools as class resources', async () => {
    const { c } = setup();
    c.effects.push({ id: 'held-talisman', name: 'Enchanted Talisman benefits', kind: 'buff', witchLinked: 'talisman',
      resources: [{ id: 'talisman-tokens:creator:activation', label: 'Talisman tokens', initial: 2 }] });
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, onRoll: () => false, onV2Commit: hostCommit(c) }) as unknown as FakeElement;
    await settle();
    // Circle of Power and Enchanted Talisman (v1) and Walk Between Worlds (v2) each show their Tokens on the card.
    expect(root.querySelectorAll('input').filter(i => i.ariaLabel === 'Tokens')).toHaveLength(3);
    expect(root.querySelectorAll('input').some(i => i.ariaLabel === 'Talisman tokens')).toBe(false);
    expect(root.querySelectorAll('output').filter(i => i.ariaLabel === 'Lunar die')).toHaveLength(1);
    const header = root.querySelector('div.ident-right')!;
    expect(header.text()).not.toContain('Tokens');
    expect(header.text()).not.toContain('Talisman tokens');
    expect(header.text()).not.toContain('Lunar die');
  });

  it('sends exactly three Commune dice to chat and spends its use only after a successful send', async () => {
    const { c } = setup();
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    const logs: string[] = [];
    let connected = false;
    const commit = hostCommit(c);
    const root = renderSheetView({ character: c, actorId: 'witch', bus: new SheetBus(), onRoll: r => { requests.push(r); return connected; },
      onLog: text => logs.push(text), onV2Commit: commit }) as unknown as FakeElement;
    await settle();
    void root.buttons('Commune')[0].click();
    await settle();
    expect(requests[0].expression).toBe('0+3d6');
    expect(requests[0].rollSource?.text).toContain('psychically experience');
    expect(requests[0].actorId).toBe('witch');
    expect(commit).not.toHaveBeenCalled();
    // v2 says so in a notice (with "Try again"); close it and use the button again, as the v1 test does.
    expect(logs).toEqual(['Not connected. The roll was not sent and nothing was spent.']);
    expect(root.buttons('Commune')[0].disabled).toBe(false);
    connected = true;
    void root.buttons('Commune')[0].click();
    await settle();
    expect(requests).toHaveLength(2);
    expect(requests[1].expression).toBe('0+3d6');
    expect(commit).toHaveBeenCalledOnce();
    const key = sourceInstances(c).find(instance => instance.name === 'Commune')!.key;
    expect(committed(commit)).toEqual([[{ type: 'use', source: key, counter: 'source', used: 1, max: 1 }]]);
    expect(c.automationState!.sources[key].counters!.source).toEqual({ used: 1, per: 'longRest' });
    expect(c.usage['feat:Commune']).toBeUndefined();
    expect(root.buttons('Commune')[0].disabled).toBe(true);
  });
});
