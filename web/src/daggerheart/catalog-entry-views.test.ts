// Domain cards, consumable effects and class features from the test catalogs as served, checked through the rendered sheet:
// automation rows fill asynchronously (`settle`), uses and state live in `c.automationState`, and costs reach the host
// through `onCommit`. Each test entry is named after the view mechanism it exercises.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Operation } from '../automation/runtime';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import type { CommitRequest } from './automation/surfaces';
import { perText } from './automation/surfaces';
import { FakeElement, installFakeDom, openDialog, settle } from '../test-support/fake-dom';
import { chosenLabels, findChoice, optionLabels, pickChoice } from '../test-support/choice';
import { sourceInstances, syncAutomationState } from './automation-state';
import type { CardPreferences } from './card-preferences';
import { cardFrom, type CompendiumEntry } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import type { ActiveEffect } from './engine';
import { sharedText } from './text-catalog';
import { trackCountText } from './texts';
import { renderSheetView, SheetBus, type RollRequest } from './view';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const entry = (category: string, id: string) => testEntry<CompendiumEntry>(category, id);
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
type Rule = { id: string; label?: string; texts?: Record<string, string>; steps: Array<Record<string, unknown>> };
const rules = (automation: unknown): Rule[] => (automation as { rules: Rule[] }).rules;
/** The button text an action rule declares. */
const buttonOf = (automation: unknown, id: string) => rules(automation).find(rule => rule.id === id)!.texts!.button;
const counterText = (left: number, max: number, per: Parameters<typeof perText>[0]) =>
  sharedText('counter.text', { uses: left, usesMax: max, period: perText(per) });
const rollToChat = () => sharedText('rollDialog.go');

type Commit = ReturnType<typeof vi.fn<(request: CommitRequest) => Promise<boolean>>>;
/** The operations of every committed request, one list per request. */
const committed = (commit: Commit): Operation[][] => commit.mock.calls.map(([request]) => request.runs.flatMap(run => run.result.operations));
const trackOf = (op: Operation) => (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track;

/**
 * A commit stub that applies what the host would to the parts of the sheet these tests read: Hope/Stress spends and source
 * counter uses (into `c.automationState`, keyed by the source instance).
 */
function hostCommit(c: CharacterSheet): Commit {
  return vi.fn(async (request: CommitRequest) => {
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
  await root.buttons(sharedText('sheet.tab.cards'))[0].click();
  await settle();
}

/** The primary (accept) button of a notice dialog. */
const accept = (dialog: FakeElement) => dialog.querySelectorAll('button').find(button => button.className.includes('primary'))!;

describe('Domain cards from the catalog', () => {
  // The card's casts are card-level actions ("<spell>: Spellcast roll") with `hideProseControls`; `dcard` renders a card's own
  // action row, since `spellBlock` hides each spell's plain Spellcast roll button.
  it.each(['card', 'list'] as const)('shows the shared instructions and one Spellcast control per spell in %s view', async view => {
    const { body } = installFakeDom();
    const choice = entry('domain-cards', 'test-spell-choice-card');
    expect(isV2(choice.automation)).toBe(true);
    const spells = choice.spells!.map(spell => spell.name);
    const c = caster();
    c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
    c.loadout = [cardFrom(choice, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    const cardPreferences: CardPreferences = {
      subscribe(listener) { listener({ view, pending: false, error: '' }); },
      load: async () => {},
      save: async () => {},
    };
    const commit = hostCommit(c);
    // The sheet bus (always present in live play) carries requested rolls into the roll dialog.
    const root = renderSheetView({ character: c, cardPreferences, bus: new SheetBus(), onRoll: request => { requests.push(request); return true; },
      onCommit: commit }) as unknown as FakeElement;
    await openCards(root);
    const card = view === 'card' ? root.querySelector('div.dcard')! : root.querySelectorAll('details')[0];
    const sections = card.querySelectorAll('div.dspell');
    expect(sections).toHaveLength(spells.length);
    // The card's shared instructions come before its spells.
    expect(card.text()).toContain(choice.text);
    expect(card.text().indexOf(choice.text!)).toBeLessThan(card.text().indexOf(spells[0]));
    // One cast control per spell: the card's action; no spell shows its plain Spellcast roll button.
    const actions = spells.map((_, index) => buttonOf(choice.automation, `action-${['gale', 'squall', 'drizzle'][index]}`));
    expect(card.buttons(sharedText('sheet.cards.spellcast'))).toHaveLength(0);
    const casts = card.buttons().filter(button => actions.includes(button.text()));
    expect(casts.map(button => button.text())).toEqual(actions);
    for (const [index, name] of spells.entries()) {
      const action = ['gale', 'squall', 'drizzle'][index];
      const cast = casts[index];
      expect(cast.disabled).toBe(false);
      void cast.click();
      await settle();
      await body.buttons(rollToChat()).at(-1)!.click();
      await settle();
      expect(requests.at(-1)?.label).toContain(name);
      // The roll's source is the card, and the cast is identified by its action (the rule's requestRoll `action`).
      expect(requests.at(-1)?.rollSource?.name).toBe(choice.name);
      // The card's own after-roll rule (`trigger-<action>`, on `source:featureAction:card:<card>:<action>`) offers the damage.
      expect(requests.at(-1)?.source).toContain(`featureAction:card:${choice.name}:${action}`);
    }
  });

  it('shows and refreshes the use counter of a card, kept in the automation state', async () => {
    installFakeDom();
    const card = entry('domain-cards', 'test-rest-use-card');
    expect(isV2(card.automation)).toBe(true);
    const c = caster();
    c.loadout = [cardFrom(card, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const bus = new SheetBus();
    const root = renderSheetView({ character: c, bus, onRoll: () => true, onCommit: hostCommit(c) }) as unknown as FakeElement;
    await openCards(root);
    expect(root.text()).toContain(counterText(1, 1, 'rest'));
    // The button carries its cost.
    const button = buttonOf(card.automation, 'action-use');
    expect(root.buttons().filter(item => item.text().includes(button)).map(item => item.text()))
      .toEqual([sharedText('cost.withCost', { text: button, cost: trackCountText('stress', 1) })]);
    const key = sourceInstances(c).find(instance => instance.name === card.name)!.key;
    // The use is kept in the source's state record (what a host batch writes), not in `c.usage`.
    c.automationState = { version: 1, sources: { [key]: { source: { kind: 'card', name: card.name }, counters: { source: { used: 1, per: 'rest' } } } } };
    bus.notify(false);
    await settle();
    expect(root.text()).toContain(counterText(0, 1, 'rest'));
    expect(root.text()).not.toContain(counterText(1, 1, 'rest'));
  });

  it('preselects one trait-choice option and the highest current printed trait in weapon damage', async () => {
    const { body } = installFakeDom();
    const card = entry('domain-cards', 'test-trait-choice-damage-card');
    expect(isV2(card.automation)).toBe(true);
    const choose = rules(card.automation)[0].steps.find(step => step.type === 'choose') as { inline: { ariaLabel: string }; options: Array<{ id: string }> };
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.loadout = [cardFrom(card, c)];
    c.traits.find(trait => trait.name === 'Finesse')!.mod = 2;
    c.traits.find(trait => trait.name === 'Agility')!.mod = 1;
    c.effects.push({ id: 'nimble', name: 'Nimble', kind: 'buff', automation: { rules: [
      { id: 'nimble', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'trait.Agility', value: 3 }] }] } } as unknown as ActiveEffect);
    c.activeWeapons.push({ name: 'Sword', slot: 'Primary', trait: 'Strength', range: 'Melee', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 });
    expect(syncAutomationState(c)).toBeUndefined();
    const rolls: RollRequest[] = [];
    const bus = new SheetBus();
    const commit = hostCommit(c);
    renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onCommit: commit });
    await settle();
    // The option rows live in the sheet's roll dialog (opened as the weapon's damage roll), not in `openRollDialog` alone.
    expect(bus.damage?.('Sword')).toBe(true);
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    const rows = dialog.querySelectorAll('div.dh-roll-option-row').filter(row => row.text().includes(card.name));
    expect(rows).toHaveLength(1);
    expect(rows[0].querySelector('input[type="checkbox"]')!.checked).toBe(true);
    // The inline choice is the shared picker; each option's label may carry its value ("Agility (+4)").
    const traits = findChoice(dialog, choose.inline.ariaLabel)!;
    const named = (id: string) => optionLabels(traits).find(label => label === id || label.startsWith(`${id} (`))!;
    expect(optionLabels(traits)).toEqual(choose.options.map(option => named(option.id)));
    // Agility is 1 printed + 3 from the effect, above Finesse's 2.
    expect(chosenLabels(traits)).toEqual([named('Agility')]);
    await pickChoice(traits, named('Finesse'));
    await settle();
    await dialog.buttons(rollToChat())[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(rolls[0].expression).toBe('1d8+2');
    expect(rolls[0].contributions?.some(part => part.label.includes(card.name) && part.expression === '2')).toBe(true);
    // The option costs nothing, so nothing is committed.
    expect(committed(commit).flat()).toEqual([]);
  });

  it('rolls an amount spell only after a successful send and charges the chosen Hope and the rest use once', async () => {
    const { body } = installFakeDom();
    const book = entry('domain-cards', 'test-amount-grimoire');
    const volley = book.spells!.find(spell => spell.name === 'Test Hope Volley')!;
    expect(isV2(volley.automation)).toBe(true);
    const amount = rules(volley.automation)[1].steps[0] as { submit: string };
    const c = caster();
    c.loadout = [cardFrom(book, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    let connected = false;
    const commit = hostCommit(c);
    const root = renderSheetView({ character: c, onRoll: request => { if (connected) requests.push(request); return connected; },
      onCommit: commit }) as unknown as FakeElement;
    await openCards(root);
    const button = buttonOf(volley.automation, 'action-use');
    expect(root.buttons(button)).toHaveLength(1);
    void root.buttons(button)[0].click();
    await settle();
    const dialog = openDialog(body)!;
    const input = dialog.querySelector('input')!;
    expect([input.min, input.max]).toEqual(['1', String(c.hope.on)]);
    // A typed amount beyond the Hope held is clamped to it; nothing is rolled or charged until the player submits.
    input.value = '5';
    await input.dispatch('change');
    expect(input.value).toBe('4');
    expect(requests).toHaveLength(0);
    input.value = '3';
    await input.dispatch('change');
    void dialog.buttons(amount.submit)[0].click();
    await settle();
    // An unsent chat roll closes the amount dialog and offers a retry in a notice. Nothing is committed.
    const notice = openDialog(body)!;
    expect(notice.text()).toContain(sharedText('sheet.notConnected.chatRoll'));
    expect(commit).not.toHaveBeenCalled();
    expect(c.hope.on).toBe(4);
    connected = true;
    await notice.buttons(sharedText('sheet.notConnected.retry'))[0].click();
    await settle();
    expect(requests).toHaveLength(1);
    expect(requests[0].expression).toBe('3d6');
    expect(commit).toHaveBeenCalledOnce();
    const key = sourceInstances(c).find(instance => instance.name === volley.name)!.key;
    expect(committed(commit)[0].map(op => [op.type, trackOf(op) ?? op.source, op.amount ?? op.used])).toEqual([['spend', 'hope', 3], ['use', key, 1]]);
    expect(c.hope.on).toBe(1);
    expect(c.automationState!.sources[key].counters!.source).toEqual({ used: 1, per: 'rest' });
    expect(c.usage[`card:${book.name}/${volley.name}`]).toBeUndefined();
    expect(root.buttons(button)[0].disabled).toBe(true);
  });

  it('gives a paid cast one control and commits its Hope and use once, only after the roll was sent', async () => {
    const { body } = installFakeDom();
    const card = entry('domain-cards', 'test-paid-cast-card');
    expect(isV2(card.automation)).toBe(true);
    const c = caster();
    c.traits.find(trait => trait.name === 'Knowledge')!.spellcast = true;
    c.loadout = [cardFrom(card, c)];
    expect(c.loadout[0].spellcast).toBe('Knowledge');
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    let connected = false;
    const commit = vi.fn(async (_request: CommitRequest) => true);
    // The sheet bus (always present in live play) carries requested rolls into the roll dialog.
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { if (connected) requests.push(request); return connected; },
      onCommit: commit }) as unknown as FakeElement;
    await openCards(root);
    expect(root.buttons(sharedText('sheet.cards.spellcast'))).toHaveLength(0);
    // The button carries its cost like other automation actions.
    const label = sharedText('cost.withCost', { text: buttonOf(card.automation, 'action-use'), cost: trackCountText('hope', 1) });
    const cast = root.buttons().filter(button => button.text().includes(buttonOf(card.automation, 'action-use')));
    expect(cast.map(button => button.text())).toEqual([label]);
    void cast[0].click();
    await settle();
    void body.buttons(rollToChat()).at(-1)!.click();
    await settle();
    expect(openDialog(body)!.text()).toContain(sharedText('sheet.requestedRoll.rejected'));
    expect(commit).not.toHaveBeenCalled();
    await accept(openDialog(body)!).click();
    connected = true;
    void root.buttons(label)[0].click();
    await settle();
    void body.buttons(rollToChat()).at(-1)!.click();
    await settle();
    expect(requests).toHaveLength(1);
    expect(requests[0].source).toContain(`featureAction:card:${card.name}:use`);
    expect(requests[0].source).toContain('spellcast');
    // The browser changes nothing itself; the single commit carries the one Hope and the rest use.
    expect(c.hope.on).toBe(4);
    expect(c.usage[`card:${card.name}`]).toBeUndefined();
    expect(committed(commit)).toEqual([[
      expect.objectContaining({ type: 'spend', amount: 1, resource: { resource: { actor: 'self', track: 'hope' } } }),
      expect.objectContaining({ type: 'use', counter: 'source', used: 1 }),
    ]]);
  });

  it('does not spend Hope or a rest use when an amount spell is canceled', async () => {
    const { body } = installFakeDom();
    const book = entry('domain-cards', 'test-amount-grimoire');
    const button = buttonOf(book.spells!.find(spell => spell.name === 'Test Hope Volley')!.automation, 'action-use');
    const c = caster();
    c.loadout = [cardFrom(book, c)];
    expect(syncAutomationState(c)).toBeUndefined();
    const onRoll = vi.fn(() => true);
    const commit = hostCommit(c);
    const root = renderSheetView({ character: c, onRoll, onCommit: commit }) as unknown as FakeElement;
    await openCards(root);
    void root.buttons(button)[0].click();
    await settle();
    const dialog = openDialog(body)!;
    await dialog.buttons(sharedText('dialog.cancel'))[0].click();
    await settle();
    expect(dialog.open).toBe(false);
    expect(openDialog(body)).toBeUndefined();
    expect(c.hope.on).toBe(4);
    expect(commit).not.toHaveBeenCalled();
    expect(c.automationState).toBeUndefined();
    expect(onRoll).not.toHaveBeenCalled();
    expect(root.buttons(button)[0].disabled).toBe(false);
  });

  it('allows a number state field to be adjusted and cleared on the card', async () => {
    installFakeDom();
    const card = entry('domain-cards', 'test-state-field-card');
    expect(isV2(card.automation)).toBe(true);
    const field = (card.automation as unknown as { presentation: { stateFields: Array<{ state: string; label: string }> } }).presentation.stateFields[0];
    const c = caster();
    c.loadout = [{ ...cardFrom(card, c), banishDifficulty: 18 }];
    // A saved `banishDifficulty` row field moves into the card's automation state (the reserved slot of that id) on load.
    expect(syncAutomationState(c)).toBeUndefined();
    const key = sourceInstances(c).find(instance => instance.name === card.name)!.key;
    expect(c.automationState!.sources[key].state).toEqual({ [field.state]: 18 });
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const root = renderSheetView({ character: c, onRoll: () => true, onCommit: commit }) as unknown as FakeElement;
    await openCards(root);
    const inputs = root.querySelectorAll('input').filter(element => element.ariaLabel === field.label);
    expect(inputs).toHaveLength(1);
    const input = inputs[0];
    expect(input.value).toBe('18');
    input.value = '17';
    await input.dispatch('change');
    await settle();
    input.value = '';
    await input.dispatch('change');
    await settle();
    // Each edit commits one setState of the card's state (the host writes it); the row field is not edited.
    expect(committed(commit)).toEqual([
      [{ type: 'setState', source: key, state: field.state, value: 17 }],
      [{ type: 'setState', source: key, state: field.state, clear: true }],
    ]);
  });
});

describe('Automatic Duality dice from consumable effects', () => {
  /** The sheet effect a host stores for the consumable's `applyEffect`. */
  function addConsumableEffect(c: CharacterSheet, id: string): Record<string, unknown> {
    const found = entry('consumables', id);
    expect(isV2(found.automation)).toBe(true);
    const step = rules(found.automation)[0].steps.find(item => item.type === 'applyEffect')! as { effect: Record<string, unknown> };
    const { key, name: effectName, kind, duration, stacking, text, automation } = step.effect;
    c.effects.push({ id: String(key), key, name: effectName, kind, until: duration, stacking, text, automation, params: {} } as never);
    return step.effect;
  }

  function open(c: CharacterSheet) {
    const { body } = installFakeDom();
    c.mancer = { done: true };
    c.traits.find(trait => trait.name === 'Agility')!.mod = 3;
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { requests.push(request); return true; },
      onCommit: commit }) as unknown as FakeElement;
    const roll = async () => {
      await settle();
      await root.querySelectorAll('div.trait').find(trait => trait.text().includes('Agility'))!.click();
      await settle();
      const dialog = body.querySelectorAll('dialog.dh-roll-dialog').at(-1)!;
      return { dialog, button: (text: string) => dialog.buttons(text)[0] };
    };
    return { roll, requests, commit };
  }

  const advantage = (die: number) => sharedText('rollDialog.advantage', { die });
  const disadvantage = (die: number) => sharedText('rollDialog.disadvantage', { die });

  it('uses the active effect\'s disadvantage die without changing advantage', async () => {
    const c = emptyCharacter('Hero');
    addConsumableEffect(c, 'test-disadvantage-die-tonic');
    const active = open(c);
    let dialog = await active.roll();
    expect(dialog.button(advantage(6))).toBeDefined();
    await dialog.button(advantage(6)).click();
    await dialog.button(rollToChat()).click();
    await settle();
    dialog = await active.roll();
    await dialog.button(disadvantage(8)).click();
    await dialog.button(rollToChat()).click();
    await settle();
    expect(active.requests.map(request => request.expression)).toEqual(['2d12+1d6+3', '2d12-1d8+3']);
    expect(active.requests[1].contributions).toContainEqual(expect.objectContaining({ expression: '-1d8' }));
    c.effects = [];
    const removed = open(c);
    dialog = await removed.roll();
    await dialog.button(disadvantage(6)).click();
    await dialog.button(rollToChat()).click();
    await settle();
    expect(removed.requests.map(request => request.expression)).toEqual(['2d12-1d6+3']);
  });

  it('keeps unrelated situational die choices available', async () => {
    const c = emptyCharacter('Hero');
    const effect = addConsumableEffect(c, 'test-die-size-powder');
    const name = String(effect.name);
    const ui = open(c);
    const { dialog, button } = await ui.roll();
    const size = dialog.querySelectorAll('.choice').find(picker => picker.all().some(item => (item.getAttribute('aria-label') ?? '').includes(name)
      && (item.getAttribute('aria-label') ?? '').includes('die size')))!;
    expect(size).toBeDefined();
    expect(chosenLabels(size)[0]).toContain('4');
    await pickChoice(size, optionLabels(size).find(label => label.includes('8'))!);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes(name))!;
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    // The standard advantage dice are untouched by the situational die.
    expect(button(advantage(6))).toBeDefined();
    await button(rollToChat()).click();
    await settle();
    expect(ui.requests).toHaveLength(1);
    expect(ui.requests[0].expression).toBe('2d12+3+1d8');
    // The option ends the effect once it is used: one commit that removes it.
    expect(committed(ui.commit).flat().filter(op => op.type === 'removeEffect')).toHaveLength(1);
  });
});

describe('Token and die controls of class features', () => {
  const CLASS = 'test-token-class';
  function setup() {
    const { body } = installFakeDom();
    const catalog = testCatalog('classes');
    const cls = catalog.entries.find(item => item.id === CLASS)!;
    const c = emptyCharacter('Tokens');
    c.className = cls.name;
    c.mancer = { done: true };
    c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
    c.traits.find(t => t.name === 'Knowledge')!.mod = 3;
    c.features = catalog.entries.filter(e => e.id === CLASS || e.parent === cls.name)
      .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), source: e.name })));
    expect(c.features.every(feature => isV2(feature.automation))).toBe(true);
    return { c, body };
  }

  /** Every resource or effect counter label the features declare, by whether it is shown only on its card. */
  const declared = (c: CharacterSheet) => {
    const steps = c.features.flatMap(feature => rules(feature.automation).flatMap(rule => rule.steps));
    const json = JSON.stringify(c.features);
    return {
      cardTokens: steps.filter(step => step.type === 'resource' && step.cardOnly === true).map(step => String(step.label)),
      bound: [...json.matchAll(/"type":"bindPool"[^}]*"label":"([^"]+)"/g)].map(match => match[1]),
      counters: c.features.flatMap(feature => ((feature.automation as { presentation?: { effectCounters?: Array<{ label: string }> } }).presentation
        ?.effectCounters ?? []).map(counter => counter.label)),
    };
  };

  it('tracks tokens and the effect die only on their cards, without exposing linked pools as class resources', async () => {
    const { c } = setup();
    const { cardTokens, bound, counters } = declared(c);
    expect([cardTokens.length, bound.length, counters.length]).toEqual([3, 1, 1]);
    c.effects.push({ id: 'held-charm', name: 'Test Charm benefits', kind: 'buff' });
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, onRoll: () => false, onCommit: hostCommit(c) }) as unknown as FakeElement;
    await settle();
    // Each token feature shows its tokens on its card.
    expect(root.querySelectorAll('input').filter(i => i.ariaLabel === cardTokens[0])).toHaveLength(cardTokens.length);
    expect(root.querySelectorAll('input').some(i => i.ariaLabel === bound[0])).toBe(false);
    expect(root.querySelectorAll('output').filter(i => i.ariaLabel === counters[0])).toHaveLength(1);
    const header = root.querySelector('div.ident-right')!;
    for (const label of [...cardTokens, ...bound, ...counters]) expect(header.text()).not.toContain(label);
  });

  it('sends exactly the Spellcast trait in dice to chat and spends its use only after a successful send', async () => {
    const { c } = setup();
    const commune = c.features.find(feature => feature.source === 'Test Token Class')!;
    const button = buttonOf(commune.automation, 'action-use');
    expect(syncAutomationState(c)).toBeUndefined();
    const requests: RollRequest[] = [];
    const logs: string[] = [];
    let connected = false;
    const commit = hostCommit(c);
    const root = renderSheetView({ character: c, actorId: 'tokens', bus: new SheetBus(), onRoll: r => { requests.push(r); return connected; },
      onLog: text => logs.push(text), onCommit: commit }) as unknown as FakeElement;
    await settle();
    void root.buttons(button)[0].click();
    await settle();
    expect(requests[0].expression).toBe('0+3d6');
    expect(requests[0].rollSource?.text).toBe(commune.text);
    expect(requests[0].actorId).toBe('tokens');
    expect(commit).not.toHaveBeenCalled();
    // A notice says so (with a retry); close it and use the button again.
    expect(logs).toEqual([sharedText('sheet.notConnected.rollNotSent')]);
    expect(root.buttons(button)[0].disabled).toBe(false);
    connected = true;
    void root.buttons(button)[0].click();
    await settle();
    expect(requests).toHaveLength(2);
    expect(requests[1].expression).toBe('0+3d6');
    expect(commit).toHaveBeenCalledOnce();
    const key = sourceInstances(c).find(instance => instance.name === commune.name)!.key;
    expect(committed(commit)).toEqual([[{ type: 'use', source: key, counter: 'source', used: 1, max: 1 }]]);
    expect(c.automationState!.sources[key].counters!.source).toEqual({ used: 1, per: 'longRest' });
    expect(c.usage[`feat:${commune.name}`]).toBeUndefined();
    expect(root.buttons(button)[0].disabled).toBe(true);
  });
});
