// Damage and follow-up rules a roll in chat runs on the rendered sheet, with test catalog entries: an attack an automation action
// requests names its damage rule (Test Feature Weapon) or the damage rule of the effect it applies (Test Effect Weapon Draught), and the
// chat Damage button runs exactly that rule; a chat-only follow-up action (Test Follow Up Card) is offered from the report of the action
// before it.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { sheetSources } from './automation/dispatch';
import type { Automation } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import type { RollMessage } from '../protocol';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { attackDamageContext } from './rollbuttons';
import { sharedText } from './text-catalog';
import { weaponDamageRule, followUpButton } from './sheet/sheet-actions';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Feature = { name: string; text: string; automation?: Automation };
type Entry = { id: string; name: string; text: string; automation?: Automation; features?: Feature[]; domain?: string; level?: number;
  cardType?: string; recall?: number };
const entry = (category: string, id: string): Entry => testCatalog<{ entries: Entry[] }>(category).entries.find(item => item.id === id)!;
type Step = { type: string; dice?: { sides: number }; weaponEffect?: string; effect?: { name: string; automation: { rules: Array<{ steps: Step[] }> } } };
const stepsOf = (automation: Automation | undefined): Step[] => (automation as unknown as { rules: Array<{ steps: Step[] }> }).rules.flatMap(rule => rule.steps);
type Texts = { texts?: { button?: string; chatButton?: string } };
const ruleOf = (automation: Automation | undefined, id: string) => (automation as unknown as { rules: Array<{ id: string } & Texts> }).rules.find(rule => rule.id === id)!;
const ROLL = () => sharedText('rollDialog.go');

const WEAPON = entry('ancestries', 'test-feature-weapon-ancestry').features!.find(item => item.name === 'Test Feature Weapon')!;
/** The die of the feature weapon's damage rule. */
const WEAPON_DIE = stepsOf(WEAPON.automation).find(step => step.type === 'requestDamage')!.dice!.sides;
const DRAUGHT = entry('consumables', 'test-effect-weapon-draught');
const DRAUGHT_EFFECT = stepsOf(DRAUGHT.automation).find(step => step.type === 'applyEffect')!.effect!;
const DRAUGHT_DIE = DRAUGHT_EFFECT.automation.rules.flatMap(rule => rule.steps).find(step => step.type === 'requestDamage')!.dice!.sides;

function hero(setup: (c: CharacterSheet) => void): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 2, spellcast: true } : trait);
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const featureWeapon = (c: CharacterSheet) => {
  c.heritage = [{ source: 'Ancestry', name: WEAPON.name, text: WEAPON.text, automation: WEAPON.automation }] as CharacterSheet['heritage'];
};

/** Commit stub that writes the staged sheet state back, as the host's batch does. */
function applyingCommit(c: CharacterSheet) {
  return vi.fn(async (request: CommitRequest) => {
    const state = request.runs.at(-1)!.result.state;
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: structuredClone(state.sources) };
    return true;
  });
}

function render(c: CharacterSheet, commit = applyingCommit(c)) {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const logs: string[] = [];
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onCommit: commit,
    onLog: text => logs.push(text), commitPostsReports: true }) as unknown as FakeElement;
  return { bus, rolls, commit, root, logs };
}

let nextId = 1;
function posted(request: RollRequest, extra: Partial<RollMessage> = {}): RollMessage {
  const id = 8800 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: request.label, expression: request.expression,
    rolls: [9, 4], total: 15, ref: request.ref, source: request.source,
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [9], total: 9 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }],
    ...extra } as RollMessage;
}

const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop');

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('attack damage of a v2 feature weapon', () => {
  it('the requested attack names its damage rule and the chat Damage button rolls that rule\'s die', async () => {
    const { body } = installFakeDom();
    const c = hero(featureWeapon);
    const ui = render(c);
    await settle();
    // The action's button shows its label (with its cost).
    const attackButton = ui.root.buttons().find(button => button.text().includes(ruleOf(WEAPON.automation, 'action-use').texts!.button!))!;
    void attackButton.click();
    await settle();
    await backdrop(body)!.buttons(ROLL())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    const tags = ui.rolls[0].source!.split(',');
    const key = sheetSources(c).sources[0].key;
    expect(tags).toContain(`v2weapon:${key}:action-damage`);
    ui.bus.deliverRoll(posted(ui.rolls[0]));
    await settle();

    const context = attackDamageContext({ source: ui.rolls[0].source });
    expect(context).toEqual({ weaponRule: { source: key, rule: 'action-damage' } });
    expect(ui.bus.damage!(WEAPON.name, false, 4, 0, undefined, undefined, 'hope', context)).toBe(true);
    await settle();
    await backdrop(body)!.buttons(ROLL())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(2);
    expect(ui.rolls[1].expression).toMatch(new RegExp(`1d${WEAPON_DIE}\\b`));
  });

  it('finds the damage rule by the source\'s name when the roll names none, and not for an unknown name', async () => {
    installFakeDom();
    const c = hero(featureWeapon);
    const ui = render(c);
    await settle();
    const key = sheetSources(c).sources[0].key;
    expect(weaponDamageRule(c, WEAPON.name)).toEqual({ sourceKey: key, ruleId: 'action-damage' });
    expect(weaponDamageRule(c, WEAPON.name, { source: key, rule: 'action-use' })).toBeUndefined();
    expect(weaponDamageRule(c, WEAPON.name, { source: 'missing', rule: 'action-damage' })).toBeUndefined();
    expect(ui.bus.damage!('Nothing Here', false)).toBe(false);
  });
});

describe('attack damage of an effect the action applies', () => {
  const tea = (c: CharacterSheet) => {
    const found = DRAUGHT;
    c.inventory = [{ name: found.name, note: '', type: 'consumable', qty: 2, automation: found.automation }] as CharacterSheet['inventory'];
  };

  it('the attack names the applied effect, whose damage rule the chat Damage button runs', async () => {
    const { body } = installFakeDom();
    const c = hero(tea);
    const commit = applyingCommit(c);
    const ui = render(c, commit);
    await settle();
    await ui.root.buttons(sharedText('sheet.tab.loot'))[0].click();
    await settle();
    void ui.root.buttons().find(button => button.text().includes(ruleOf(DRAUGHT.automation, 'action-throw').texts!.button!))!.click();
    await settle();
    await backdrop(body)!.buttons(ROLL())[0].click();
    await settle();
    const tags = ui.rolls[0].source!.split(',');
    expect(tags).toContain(`v2weaponEffect:${encodeURIComponent(DRAUGHT_EFFECT.name)}`);
    const context = attackDamageContext({ source: ui.rolls[0].source })!;
    const teaKey = sheetSources(c).sources[0].key;
    expect(context.weaponRule).toEqual({ source: teaKey, rule: 'action-damage', effect: DRAUGHT_EFFECT.name });
    // Before the action applied its effect there is no damage to roll.
    expect(weaponDamageRule(c, DRAUGHT.name, context.weaponRule)).toBeUndefined();

    ui.bus.deliverRoll(posted(ui.rolls[0]));
    await settle();
    // The host stores the effect the action applied, naming the requesting source.
    const applied = commit.mock.calls.flatMap(([request]) => request.runs).flatMap(run => run.result.operations)
      .find(op => op.type === 'applyEffect')!;
    const { duration, ...definition } = structuredClone(applied.effect) as Record<string, unknown>;
    c.effects.push({ ...definition, id: applied.id, until: duration, source: DRAUGHT.name, sourceKey: applied.source } as never);
    expect(syncAutomationState(c)).toBeUndefined();
    const effectKey = sheetSources(c).sources.find(source => source.kind === 'effect')!.key;
    expect(weaponDamageRule(c, DRAUGHT.name, context.weaponRule)).toEqual({ sourceKey: effectKey, ruleId: 'action-damage' });

    expect(ui.bus.damage!(DRAUGHT.name, false, 4, 0, undefined, undefined, 'hope', context)).toBe(true);
    await settle();
    await backdrop(body)!.buttons(ROLL())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(2);
    expect(ui.rolls[1].expression).toMatch(new RegExp(`1d${DRAUGHT_DIE}\\b`));
  });
});

describe('chat-only follow-up actions', () => {
  const delver = (c: CharacterSheet) => {
    const found = entry('domain-cards', 'test-follow-up-card');
    c.loadout = [{ name: found.name, domain: found.domain!, level: found.level!, type: found.cardType as DomainCard['type'], recall: found.recall!,
      text: found.text, automation: found.automation as never }];
  };

  it('offers the Spellcast follow-up with the chat button text, blocked without a Spellcast trait', async () => {
    for (const spellcast of [true, false]) {
      installFakeDom();
      const c = hero(sheet => {
        delver(sheet);
        if (!spellcast) sheet.traits = sheet.traits.map(trait => ({ ...trait, spellcast: false }));
      });
      const ui = render(c);
      await settle();
      const key = sheetSources(c).sources[0].key;
      const followUp = (await ui.bus.chatFollowUp!(key, 'action-deeper'))!;
      const card = entry('domain-cards', 'test-follow-up-card');
      expect(followUp.text).toBe(ruleOf(card.automation, 'action-deeper').texts!.chatButton);
      expect(followUp.blocker ?? null).toBe(spellcast ? null : sharedText('v2sheet.error.noSpellcastTrait'));
      expect(followUp.rollSource?.name).toBe(card.name);
      // The sheet action itself is not a chat follow-up.
      expect(await followUpButton(c, {}, key, 'action-use')).toBeUndefined();
      expect(await followUpButton(c, {}, 'missing', 'action-deeper')).toBeUndefined();
    }
  });

  it('runs the follow-up\'s Spellcast roll from chat and is blocked on a read-only sheet', async () => {
    const { body } = installFakeDom();
    const c = hero(delver);
    const ui = render(c);
    await settle();
    const key = sheetSources(c).sources[0].key;
    const followUp = (await ui.bus.chatFollowUp!(key, 'action-deeper'))!;
    const running = followUp.run();
    await settle();
    await backdrop(body)!.buttons(ROLL())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].source!.split(',')).toEqual(expect.arrayContaining(['spellcast', 'trait:Instinct']));
    ui.bus.deliverRoll(posted(ui.rolls[0]));
    await settle();
    expect(await running).toBe('');

    expect((await followUpButton(c, { readOnly: () => true }, key, 'action-deeper'))!.blocker).toBe(sharedText('blocked.readOnly'));
  });
});

describe('linked damage of an attack option', () => {
  // The option that adds linked damage (Test Linked Damage Card) names its source in the roll's tags, so the chat Damage button finds it
  // by data.
  it('tags the attack with the linked damage and the sheet key of the option that added it', async () => {
    const { body } = installFakeDom();
    const rage = entry('domain-cards', 'test-linked-damage-card');
    const c = hero(c => {
      c.traits = c.traits.map(trait => trait.name === 'Strength' ? { ...trait, mod: 2 } : trait);
      c.activeWeapons.push({ name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
      c.loadout = [{ name: rage.name, level: rage.level!, domain: rage.domain!, type: 'Ability', recall: rage.recall!, text: rage.text,
        automation: rage.automation } as DomainCard];
    });
    const ui = render(c);
    await settle();
    await ui.root.buttons(sharedText('sheet.tab.equipment'))[0].click();
    await settle();
    void ui.root.buttons().find(button => button.text().startsWith(sharedText('sheet.equip.attack', { modifier: '' })))!.click();
    await settle();
    const dialog = backdrop(body)!;
    for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons(ROLL())[0].click();
    await settle();
    const tags = ui.rolls.at(-1)!.source!.split(',');
    // Twice the Strength of 2, as the card's linkedDamage declares.
    expect(tags).toContain('linkedDamage:4');
    expect(tags).toContain(`linkedDamageSource:card:${rage.name}`);
  });
});
