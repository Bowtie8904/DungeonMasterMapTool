// G2e: chat follow-ups (Thought Delver's followUpAction, chatDamage), Superior Alconite Crystal's expendOn, Hallowed Hope's
// extraHopeDie, a roll option's inert damage and the pending-effect attack damage. Each case converts the maintained entry (or a
// minimal v1 entry) and compares what the v2 run asks for, pays and reports with what v1's sheet and host do for the same sheet.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { CANCELLED, runRule, type DamageRequest, type Interactions, type RollRequest } from '../automation-v2/runtime';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { actionButtonText, actionTextVars } from './engine';
import { attackDamageContext, rerollRequestFor, v2WeaponEffectTag, v2WeaponTag } from './rollbuttons';
import { postedRoll, v2AutomaticRollTriggers, v2DamageRule, v2FollowUp, v2OptionTag, v2RunAction } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest as SheetRollRequest } from './view';
import type { Automation } from '../automation-v2/v1-types';

import { withTexts } from '../automation-v2/test-texts';
type Entry = { id: string; name: string; domain?: string; text?: string; automation?: Automation; features?: { name: string; automation?: Automation }[] };
function entry(file: string, id: string): Entry {
  const found = (JSON.parse(v1CatalogText(file)).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}
function convertEntry(file: string, id: string, category: Category): Entry {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [entry(file, id)] }).entries[0] as unknown as Entry;
}
const rule = (automation: unknown, id: string): Rule => (automation as V2Automation).rules.find(item => item.id === id)!;

function sheet(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 3, spellcast: true } : trait);
  return c;
}

let nextId = 1;
function message(extra: Partial<RollMessage> = {}): RollMessage {
  const id = 7000 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Spellcast', expression: '1d12+1d12+1d4+3',
    rolls: [9, 4, 4], total: 20, source: 'action,trait:Instinct,spellcast', actorId: 'hero', ...extra };
}

/** Runs a rule of the sheet's source `index` with the sheet's option tags (`optionTag`), recording what it asks for. */
async function run(c: CharacterSheet, ruleId: string, roll?: RollMessage, index = 0, answers: Partial<Interactions> = {}) {
  expect(syncAutomationState(c)).toBeUndefined();
  const sources = sheetSources(c).sources;
  const source = sources[index];
  const asked: { damage: DamageRequest[]; rolls: RollRequest[] } = { damage: [], rolls: [] };
  const interactions: Interactions = { requestDamage: request => { asked.damage.push(request); return true; },
    requestRoll: request => { asked.rolls.push(request); return CANCELLED; }, ...answers };
  const result = await runRule({ ...sheetContext(c, { sources }), interactions, optionTag: (s, id) => v2OptionTag(c, s, id) }, source, ruleId,
    roll ? { roll: postedRoll(c, roll)!.roll } : undefined);
  return { result, asked, source };
}

describe('G2e Thought Delver: followUpAction', () => {
  it('converts the host-owned payment with a follow-up naming the chat-only Spellcast roll', () => {
    const card = convertEntry('domain-cards.json', 'thought-delver', 'domain-cards');
    expect(rule(card.automation, 'action-use').followUp).toBe('action-delve');
    expect(rule(card.automation, 'action-delve').trigger).toEqual({ type: 'action', visibility: 'chat' });
    expect(rule(card.automation, 'action-delve').steps).toContainEqual(expect.objectContaining({ type: 'requestRoll', trait: 'spellcast' }));
    // v1's host refuses a follow-up that is not a chatOnly action roll; so does the converter.
    expect(() => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X',
      automation: { actions: [{ id: 'use', label: 'Use', hostOwned: true, followUpAction: 'delve', report: { text: 'Used.' } },
        { id: 'delve', label: 'Delve' }] } }] })).toThrow(/chatOnly action with actionRoll/);
    // v1 attaches the button only to an action its host runs; a sheet-run action posts none.
    expect(() => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X',
      automation: { actions: [{ id: 'use', label: 'Use', followUpAction: 'delve', report: { text: 'Used.' } },
        { id: 'delve', label: 'Delve', chatOnly: true, actionRoll: { trait: 'spellcast' } }] } }] })).toThrow(/host runs/);
  });

  it('pays the Hope with the report that carries the follow-up, and offers the follow-up button like v1', async () => {
    const card = convertEntry('domain-cards.json', 'thought-delver', 'domain-cards');
    const v1 = entry('domain-cards.json', 'thought-delver');
    for (const spellcast of [true, false]) {
      installFakeDom();
      const c = sheet();
      if (!spellcast) c.traits = c.traits.map(trait => ({ ...trait, spellcast: false }));
      c.loadout = [{ name: card.name, domain: 'Grace', level: 5, type: 'Spell', recall: 2, text: '', automation: card.automation } as CharacterSheet['loadout'][number]];
      expect(syncAutomationState(c)).toBeUndefined();
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      const bus = new SheetBus();
      renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: commit, v2CommitReports: true });
      await settle();
      const key = sheetSources(c).sources[0].key;
      expect(await v2RunAction(c, { commit, commitReports: true }, { sourceKey: key, ruleId: 'action-use', changed: 'Use', rowLabel: card.name })).toBe('');
      expect(commit).toHaveBeenCalledOnce();
      const request = commit.mock.calls[0][0];
      // v1's host: cost {hope: 1}, the report text, and actionFollowUp {name, id: 'delve', label}.
      expect(request.runs[0].result.operations.map(op => op.type)).toEqual(['spend', 'report']);
      expect(request.reports).toEqual([expect.objectContaining({ followUp: { rule: 'action-delve', source: key },
        lines: expect.arrayContaining(["Read the target's vague surface thoughts. You may make a Spellcast Roll from this message to delve deeper."]) })]);
      // The chat button: v1 shows the follow-up's chatButton text, disabled with its actionBlocker.
      const source = sheetSources(c).sources[0];
      const followUp = (await bus.v2FollowUp!(source.key, 'action-delve'))!;
      const definition = v1.automation!.actions!.find(action => action.id === 'delve')!;
      expect(followUp.text).toBe(actionButtonText(definition.texts?.chatButton ?? definition.label, actionTextVars({ actor: c.name, source: v1.name, action: definition }), ''));
      // v1's actionBlocker of the follow-up (v1 retired, task M2).
      expect(followUp.blocker ?? null).toBe(spellcast ? null : 'No Spellcast trait is available');
      expect(await v2FollowUp(c, {}, source.key, 'action-use')).toBeUndefined();
    }
  });
});

describe('G2e chatDamage', () => {
  it('becomes a chat action whose spell damage dialog is titled by the source and costs nothing, as v1\'s actionDamage button', async () => {
    const converted = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'wall', name: 'Wall',
      automation: { actions: [{ id: 'use', label: 'Use', hostOwned: true, cost: { hope: 1 }, report: { text: 'Raised.' }, chatDamage: { dice: 'd12' } }] } }] })
      .entries[0] as unknown as Entry;
    expect(rule(converted.automation, 'action-use').followUp).toBe('action-use-chat-damage');
    expect(rule(converted.automation, 'action-use-chat-damage')).toEqual({ id: 'action-use-chat-damage', label: 'Damage',
      trigger: { type: 'action', visibility: 'chat' }, texts: { chatButton: 'Damage', roll: '{source}' }, presentation: { noReport: true },
      steps: [{ type: 'requestDamage', dice: { count: 1, sides: 12 }, damageType: 'magic', spell: true }] });
    const c = sheet();
    c.loadout = [{ name: 'Wall', domain: 'Codex', level: 1, type: 'Spell', recall: 0, text: '', automation: converted.automation } as CharacterSheet['loadout'][number]];
    const { result, asked } = await run(c, 'action-use-chat-damage');
    // v1: bus.spellDamage(rollSource.name, {dice: 'd12'}, false, () => {}) - magic, spelldamage, not critical, nothing paid.
    expect(asked.damage).toEqual([{ dice: { count: 1, sides: 12 }, damageType: 'magic', spell: true, origin: { source: sheetSources(c).sources[0].key, rule: 'action-use-chat-damage' } }]);
    expect(result.status === 'completed' && result.operations.map(op => op.type)).toEqual(['requestDamage']);
    expect(() => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X',
      automation: { actions: [{ id: 'use', label: 'Use', hostOwned: true, chatDamage: { dice: 'd12' }, followUpAction: 'x' }] } }] })).toThrow(/both buttons/);
  });
});

describe('G2e Superior Alconite Crystal: expendOn', () => {
  const tag = 'option:item:Superior Alconite Crystal:crystal';

  /** The shared cases whose v1 result the Java host check (OnlineSessionServer.optionDieShows) asserts. */
  const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/expend-parity.json', import.meta.url)), 'utf8')) as
    { label: string; face: number; cases: { name: string; hope: number; fear: number; crystal?: number; extra?: number; expends: boolean }[] };
  /** The case's roll as the host posts it: the option's contribution keeps its tag (tagOptionDetails). */
  const fixtureRoll = (item: typeof fixture.cases[number]) => message({ rolls: [item.hope, item.fear, ...item.crystal !== undefined ? [item.crystal] : [],
    ...item.extra !== undefined ? [item.extra] : []], source: `action,trait:Instinct,spellcast${item.crystal !== undefined ? `,${tag}` : ''}`,
  breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [item.hope], total: item.hope }, { label: 'Fear die', expression: '1d12', rolls: [item.fear], total: item.fear },
    ...item.crystal !== undefined ? [{ label: fixture.label, expression: '0+1d4', rolls: [item.crystal], total: item.crystal, option: tag }] : [],
    ...item.extra !== undefined ? [{ label: 'Other Charm', expression: '0+1d4', rolls: [item.extra], total: item.extra, option: 'option:item:Other Charm:charm' }] : []] });

  it('empties the pool exactly on the shared cases where v1\'s host does, with v1\'s card line', async () => {
    const item = convertEntry('items.json', 'superior-alconite-crystal', 'items');
    expect(rule(item.automation, 'option-crystal-expend').trigger).toMatchObject({ type: 'roll', phase: 'after', activation: 'automatic', repeatable: true });
    for (const kase of fixture.cases) {
      const c = sheet();
      c.inventory = [{ name: item.name, qty: 1, type: 'gear', automation: item.automation } as CharacterSheet['inventory'][number]];
      const m = fixtureRoll(kase);
      const { result, source } = await run(c, 'option-crystal-expend', m);
      expect(v2OptionTag(c, source, 'crystal')).toBe(tag);
      const operations = result.status === 'completed' ? result.operations : [];
      expect(operations.length > 0, kase.name).toBe(kase.expends);
      if (kase.expends) expect(operations).toEqual([
        expect.objectContaining({ type: 'change', operation: 'set', requested: 0 }),
        expect.objectContaining({ type: 'report', text: 'Superior Alconite Crystal rolled 4: its energy is expended until it is recharged as a downtime move.' })]);
    }
    // A roll without the option is not this rule's: it is skipped by its condition.
    const c = sheet();
    c.inventory = [{ name: item.name, qty: 1, type: 'gear', automation: item.automation } as CharacterSheet['inventory'][number]];
    const { result } = await run(c, 'option-crystal-expend', message());
    expect(result.status).toBe('skipped');
  });

  it('a repeat of the roll keeps the option\'s tag on its contribution, so a repeat that shows the face empties the pool, as v1', async () => {
    const item = convertEntry('items.json', 'superior-alconite-crystal', 'items');
    const original = fixtureRoll(fixture.cases[1]);
    const repeat = rerollRequestFor(original, { title: 'Reroll', source: 'Lucky', die: 'duality' })!;
    expect(repeat.contributions!.find(part => part.label === fixture.label)).toMatchObject({ option: tag });
    expect(repeat.source!.split(',')).toEqual(expect.arrayContaining([tag, 'reroll']));
    // The host posts the repeat with new faces; its option entry keeps the tag (tagOptionDetails), and the 4 now empties the pool.
    const posted = message({ rolls: [2, 5, 4], source: repeat.source, breakdown: repeat.contributions!.map(part => ({ ...part,
      rolls: part.label === 'Hope die' ? [2] : part.label === 'Fear die' ? [5] : part.label === fixture.label ? [4] : [], total: 0 })) });
    const c = sheet();
    c.inventory = [{ name: item.name, qty: 1, type: 'gear', automation: item.automation } as CharacterSheet['inventory'][number]];
    const { result } = await run(c, 'option-crystal-expend', posted);
    expect(result.status === 'completed' && result.operations.map(op => op.type)).toEqual(['change', 'report']);
  });

  it('round trip: the roll dialog tags the option\'s contribution, the host keeps it on the entry, postedDice exposes it', async () => {
    const automation = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'items', entries: [{ id: 'charm', name: 'Charm',
      automation: { resources: [{ id: 'charm', label: 'Charged', initial: 1, max: 1 }],
        rollOptions: [{ id: 'spark', label: 'Charm', roll: 'action', dice: '1d4', requiresResource: 'charm', expendOn: 4 }] } }] }).entries[0].automation;
    const { body } = installFakeDom();
    const c = sheet();
    c.inventory = [{ name: 'Charm', qty: 1, type: 'gear', automation } as CharacterSheet['inventory'][number]];
    expect(syncAutomationState(c)).toBeUndefined();
    const rolls: SheetRollRequest[] = [];
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
      onV2Commit: async () => true }) as unknown as FakeElement;
    await settle();
    await root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    await dialog.querySelectorAll('div.dh-roll-option-row').find(row => row.text().includes('Charm'))!.querySelector('input')!.toggle(true);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    const charmTag = 'option:item:Charm:spark';
    const part = rolls[0].contributions!.find(item => item.option !== undefined)!;
    expect(part).toMatchObject({ option: charmTag, expression: expect.stringContaining('1d4') });
    expect(rolls[0].source!.split(',')).toContain(charmTag);
    // The host (OnlineSessionServer.tagOptionDetails, AutomationBatchG2eTest) copies the tag onto the entry with the contribution's label.
    const m = message({ kind: 'duality', rolls: [5, 3, 4], source: rolls[0].source, breakdown: rolls[0].contributions!.map(item => ({
      label: item.label, expression: item.expression, rolls: item === part ? [4] : /^1d12$/.test(item.expression) ? [item.label === 'Hope die' ? 5 : 3] : [],
      total: 0, ...item.option && { option: item.option } })) });
    const event = postedRoll(c, m)!.roll;
    expect(event.dice.filter(die => die.option === charmTag).map(die => die.face)).toEqual([4]);
    const { result } = await run(c, 'option-spark-expend', m);
    expect(result.status === 'completed' && result.operations.map(op => op.type)).toEqual(['change', 'report']);
  });
});

/** A sheet with the converted Hallowed Hope feature, the Fourth Circle pool stand-in, and `extra` v2 features before them. */
function hallowedSheet(left: number, extra: CharacterSheet['features'] = []): CharacterSheet {
  const raw = entry('classes.json', 'summoner-theurgy-mastery').features!.find(feature => feature.name === 'Hallowed Hope')!;
  const hallowed = (convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes',
    entries: [{ id: 'mastery', name: 'Mastery', features: [raw] }] }).entries[0] as unknown as Entry).features![0];
  const circle = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [{ id: 'circle', name: 'Fourth Circle',
    automation: { resources: [{ id: 'summoner-circle-4', label: 'Fourth Circle', initial: 0, max: 1 }] } }] }).entries[0].automation;
  const c = sheet();
  c.features = [...extra, { source: 'Class', name: 'Hallowed Hope', text: '', automation: hallowed.automation },
    { source: 'Class', name: 'Fourth Circle', text: '', automation: circle }] as CharacterSheet['features'];
  c.resources = { 'summoner-hallowed-hope': left, 'summoner-circle-4': 1 };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('G2e Hallowed Hope: roll order and repeats', () => {
  const hallowedTag = 'option:feat:Hallowed Hope:hallowed-hope';

  it('a repeat of the roll (tagged reroll) rolls no free extra Hope die: v1 charges the option again, a v2 repeat pays nothing', async () => {
    const c = hallowedSheet(2);
    const index = sheetSources(c).sources.findIndex(source => source.name === 'Hallowed Hope');
    const first = await run(c, 'option-hallowed-hope-extra-hope-die', message({ rolls: [5, 7], source: `action,${hallowedTag}`, breakdown: undefined }), index);
    expect(first.result.status).toBe('completed');
    const repeat = await run(c, 'option-hallowed-hope-extra-hope-die', message({ rolls: [5, 7], source: `action,${hallowedTag},reroll`, breakdown: undefined }), index);
    expect(repeat.result.status).toBe('skipped');
  });

  it('the extra die applies first and the other automatic rules see the changed outcome, as on v1\'s host', async () => {
    // An automatic rule listed before Hallowed Hope that reacts to a roll with Fear.
    const watch = { rules: [{ id: 'watch', label: 'Fear Watch', trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'automatic' },
      condition: { expr: 'event.roll.outcome == "fear"' }, steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1 }] }] };
    for (const [extraHope, fearRuns] of [[10, false], [3, true]] as const) {
      installFakeDom();
      const c = hallowedSheet(2, [{ source: 'Class', name: 'Fear Watch', text: '', automation: withTexts(watch, 'Fear Watch', 'Class') }] as unknown as CharacterSheet['features']);
      const m = message({ rolls: [3, 7], total: 12, outcome: 'fear', source: `action,trait:Instinct,${hallowedTag}`, breakdown: undefined });
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      const rollUpdated = vi.fn(async (_m: RollMessage) => ({ ...m, rolls: [Math.max(3, extraHope), 7], total: 12 - 3 + Math.max(3, extraHope),
        ...extraHope > 7 ? { outcome: 'hope' as const } : {} }));
      await v2AutomaticRollTriggers(c, { commit, rollUpdated }, postedRoll(c, m)!);
      // First commit: the extra die alone (the rule that changes the roll), armed for the roll's update before it is sent.
      expect(rollUpdated).toHaveBeenCalledOnce();
      expect(commit.mock.calls[0][0].runs.map(item => item.rule)).toEqual(['option-hallowed-hope-extra-hope-die']);
      expect(commit.mock.calls[0][0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'dualityDice', operation: 'extraDie' }));
      // Then the others on the changed roll: Fear Watch runs only when the roll still has Fear.
      const later = commit.mock.calls.slice(1).flatMap(call => call[0].runs.map(item => item.rule));
      expect(later, String(extraHope)).toEqual(fearRuns ? ['watch'] : []);
      if (fearRuns) expect(commit.mock.calls[1][0].runs[0].roll).toMatchObject({ rolls: [3, 7] });
    }
  });
});

describe('G2e Hallowed Hope: extraHopeDie', () => {
  it('rolls the host\'s extra Hope die on the posted roll and dismisses the manifestation once no dice remain', async () => {
    // The mastery's other feature (the entity, task J) does not convert yet; the Hallowed Hope feature is its own source.
    const raw = entry('classes.json', 'summoner-theurgy-mastery').features!.find(feature => feature.name === 'Hallowed Hope')!;
    const hallowed = (convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes',
      entries: [{ id: 'mastery', name: 'Mastery', features: [raw] }] }).entries[0] as unknown as Entry).features![0];
    expect(rule(hallowed.automation, 'option-hallowed-hope-extra-hope-die').steps[0]).toEqual({ type: 'dualityDice', operation: 'extraDie', die: 'hope' });
    for (const left of [1, 0]) {
      const c = sheet();
      // The Fourth Circle declares the circle pool the manifestation occupies. It is still v1 (its entity is task J), and a v2
      // write reaches only a pool a v2 source shares (N2), so this sheet carries a converted stand-in for it.
      const circle = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [{ id: 'circle', name: 'Fourth Circle',
        automation: { resources: [{ id: 'summoner-circle-4', label: 'Fourth Circle', initial: 0, max: 1 }] } }] }).entries[0].automation;
      c.features = [{ source: 'Class', name: 'Hallowed Hope', text: '', automation: hallowed.automation },
        { source: 'Class', name: 'Fourth Circle', text: '', automation: circle }] as CharacterSheet['features'];
      c.resources = { 'summoner-hallowed-hope': left, 'summoner-circle-4': 1 };
      const { result, source } = await run(c, 'option-hallowed-hope-extra-hope-die',
        message({ rolls: [5, 7], total: 15, source: 'action,trait:Instinct,option:feat:Hallowed Hope:hallowed-hope', breakdown: undefined }));
      // The feature's option is tagged only because a rule of it reads the tag (v1's own feature options stay untagged).
      expect(v2OptionTag(c, source, 'hallowed-hope')).toBe('option:feat:Hallowed Hope:hallowed-hope');
      const types = result.status === 'completed' ? result.operations.map(op => op.type) : [JSON.stringify(result)];
      // v1 (applyExtraHopeDie): the extra die, then resources[dismiss] = 0 and its line when the resource is empty.
      expect(types).toEqual(left ? ['dualityDice'] : ['dualityDice', 'change', 'report']);
    }
    expect(() => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [{ id: 'x', name: 'X',
      automation: { resources: [{ id: 'dice', label: 'Dice', initial: 1 }], rollOptions: [{ id: 'o', label: 'O', roll: 'duality',
        extraHopeDie: { resource: 'dice' } }] } }] })).toThrow(/hostOwned/);
  });
});

describe('G2e pending-effect attack damage', () => {
  it('the attack carries the damage rule of the effect it applies, which the chat Damage button runs on the applied effect', () => {
    const automation = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'items', entries: [{ id: 'shard', name: 'Shard',
      automation: { actions: [{ id: 'throw', label: 'Throw', actionRoll: { trait: 'Finesse', attack: true }, steps: [{ op: 'effect',
        effect: { name: 'Shard: damage', kind: 'buff', until: 'manual', text: 'x', actions: [{ id: 'damage', label: 'Roll damage', damage: { dice: '1d20', fixed: true, type: 'magic' } }] } }] }] } }] })
      .entries[0].automation as V2Automation;
    expect(rule(automation, 'action-throw').steps).toContainEqual(expect.objectContaining({ type: 'requestRoll', weapon: 'action-damage', weaponEffect: 'Shard: damage' }));
    // The tags name the source's rule and the effect; the effect key survives the comma-separated tag list.
    expect(attackDamageContext({ source: `attack,${v2WeaponTag('item-1', 'action-damage')},${v2WeaponEffectTag('Shard, damage')}` }))
      .toEqual({ v2Weapon: { source: 'item-1', rule: 'action-damage', effect: 'Shard, damage' } });
    const c = sheet();
    expect(v2DamageRule(c, 'Shard', { source: 'item-1', rule: 'action-damage', effect: 'Shard: damage' })).toBeUndefined();
  });

  it('the converted pending-effect entries now wait only for G3 endEffect', () => {
    for (const id of ['dragonbloom-tea', 'abyssal-sap', 'demon-toad-bile', 'unstable-arcane-shard'])
      expect(() => convertEntry('consumables.json', id, 'consumables'), id).not.toThrow(/effect this attack applies/);
  });
});
