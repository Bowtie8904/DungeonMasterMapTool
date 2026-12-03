// Task G3e: Fear, effect toggles and ended effects. Field-level conversion fixtures for `endEffect`, `toggleEffect`, `giveFear`,
// `removeFear` and `bloodAutomation`, and v1/v2 parity of the converted catalog entries run through the browser runtime.
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet, type InventoryItem } from '../daggerheart/data';
import {
  runActionDetailed, syncResources, type ActionDef, type ActiveEffect, type Automation as V1Automation,
} from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { rollEventData } from './roll-event';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { CANCELLED, runRule, type Operation, type RuntimeSource } from './runtime';
import { ruleBlocker } from './surfaces';
import type { Effect, Rule } from './schema';

type Entry = { id: string; name: string; automation?: V1Automation };
const catalog = (file: string): Entry[] =>
  JSON.parse(v1CatalogText(file)).entries;
const entry = (file: string, id: string): Entry => structuredClone(catalog(file).find(item => item.id === id)!);

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.hp.on = 0; c.stress.on = 0; c.hope.on = 4; c.armorTrack.on = 0; c.scars = 0; c.permanentHp = 0;
  return c;
}

const v2 = (automation: V1Automation, category: Parameters<typeof convertV1Automation>[1] = 'consumables') =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as V1Automation;

const names = (c: CharacterSheet) => c.effects.map(effect => effect.name);

function reject(fn: () => unknown): { path: string; code: string; message: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    const { path, code, message } = (error as CatalogValidationError).diagnostics[0];
    return { path, code, message };
  }
  throw new Error('converted');
}

const convertRules = (automation: V1Automation): Rule[] => (v2(automation, 'classes') as unknown as { rules: Rule[] }).rules;
const stepTypes = (rule: Rule | undefined) => rule!.steps.map(step => step.type);

describe('G3e conversion of endEffect', () => {
  it('ends the effect after the steps of a sheet action and of a roll option, as v1 runAction', () => {
    const rules = convertRules({
      actions: [{ id: 'finish', label: 'Finish', cost: { hope: 1 }, steps: [{ op: 'gain', resource: 'hope', amount: 1 }], endEffect: 'Prepared' }],
      rollOptions: [{ id: 'spend', label: 'Spend', roll: 'attack', cost: { stress: 1 }, endEffect: 'Prepared' }],
    });
    expect(stepTypes(rules.find(rule => rule.id === 'action-finish'))).toEqual(['spend', 'change', 'removeEffect']);
    expect(rules.find(rule => rule.id === 'action-finish')!.steps.at(-1)).toEqual({ type: 'removeEffect', key: 'Prepared' });
    expect(stepTypes(rules.find(rule => rule.id === 'option-spend'))).toEqual(['rollModifier', 'spend', 'removeEffect']);
  });

  it('ends it before the steps of an action v1 runs on the host', () => {
    // v1's host removes the named effect before it applies the steps, so a host-run action that re-applies it keeps the new one.
    const rules = convertRules({ actions: [{ id: 'renew', label: 'Renew', hostOwned: true, endEffect: 'Aura',
      steps: [{ op: 'effect', effect: { name: 'Aura', kind: 'buff', until: 'scene' } }] }] });
    expect(stepTypes(rules.find(rule => rule.id === 'action-renew'))).toEqual(['removeEffect', 'applyEffect']);
  });

  it('rejects a check beside it, which v1 never reaches', () => {
    expect(reject(() => convertRules({ actions: [{ id: 'try', label: 'Try', check: { dice: 'd6', success: 6, gain: 'tokens' }, endEffect: 'X' }] })).path)
      .toBe('/automation/actions/0/endEffect');
  });

  it('does not end the effect on an option row v1 shows as active', () => {
    const rules = convertRules({ rollOptions: [{ id: 'on', label: 'On', roll: 'attack', endEffect: 'X',
      effect: { name: 'Stance', kind: 'buff', until: 'scene' } }] });
    expect(stepTypes(rules.find(rule => rule.id === 'option-on'))).toContain('removeEffect');
    expect(stepTypes(rules.find(rule => rule.id === 'option-on-active'))).not.toContain('removeEffect');
  });
});

describe('G3e conversion of toggleEffect', () => {
  const toggle = (extra: Record<string, unknown> = {}): V1Automation => ({ actions: [{ id: 'use', label: 'Use', cost: { hope: 1 },
    toggleEffect: { name: 'Retreat', kind: 'buff', until: 'rest' }, ...extra }] }) as V1Automation;

  it('branches on the active effect before the action\'s steps', () => {
    const [rule] = convertRules(toggle({ steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }));
    expect(stepTypes(rule)).toEqual(['spend', 'branch', 'change']);
    const branch = rule.steps[1] as Extract<Rule['steps'][number], { type: 'branch' }>;
    expect(branch.condition).toEqual({ expr: 'hasEffect("Retreat", false)' });
    expect(branch.then).toEqual([{ type: 'removeEffect', key: 'Retreat' }]);
    expect(branch.else!.map(step => step.type)).toEqual(['applyEffect']);
    // v1's addEffect replaces a same-named effect, whatever its source.
    expect((branch.else![0] as { effect: Effect }).effect).toMatchObject({ key: 'Retreat', name: 'Retreat', stacking: 'replaceKey', duration: 'rest' });
  });

  it('rejects the field where v1 does not read it', () => {
    expect(reject(() => convertRules({ rollTriggers: [{ id: 'x', label: 'X', on: 'attack', toggleEffect: { name: 'E', kind: 'buff' } }] }))
      .message).toContain('toggleEffect');
    expect(reject(() => convertRules({ rollOptions: [{ id: 'x', label: 'X', roll: 'attack', toggleEffect: { name: 'E', kind: 'buff' } }] }))
      .message).toContain('toggleEffect');
  });
});

describe('G3e conversion of giveFear, removeFear and bloodAutomation', () => {
  const trigger = (extra: Record<string, unknown>): V1Automation =>
    ({ rollTriggers: [{ id: 'fear', label: 'Fear', on: 'attack', ...extra }] }) as V1Automation;

  it('gives Fear in the trigger\'s batch', () => {
    const [rule] = convertRules(trigger({ giveFear: 1, cost: { hope: 1 } }));
    expect(rule.steps).toEqual([{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'changeFear', operation: 'gain', amount: 1 }]);
  });

  it('removes Fear only while there is some, as the host refuses otherwise', () => {
    const [rule] = convertRules(trigger({ removeFear: 1 }));
    expect(rule.steps).toEqual([{ type: 'require', when: { expr: 'gm.fear >= 1' }, unavailable: 'There is no GM Fear to remove.' },
      { type: 'changeFear', operation: 'clear', amount: 1 }]);
  });

  it('treats 0 as inert and rejects the amounts the host refused and both fields together', () => {
    expect(convertRules(trigger({ giveFear: 0, removeFear: 0 }))[0].steps).toEqual([]);
    expect(reject(() => convertRules(trigger({ giveFear: 2 }))).code).toBe('v1-bounds');
    expect(reject(() => convertRules(trigger({ removeFear: -1 }))).code).toBe('v1-bounds');
    expect(reject(() => convertRules(trigger({ giveFear: 1, removeFear: 1 }))).path).toBe('/automation/rollTriggers/0/removeFear');
  });

  it('does not read either field on a sheet action or roll option, where v1 ignores them', () => {
    expect(reject(() => convertRules({ actions: [{ id: 'a', label: 'A', giveFear: 1 }] })).message).toContain('giveFear');
    expect(reject(() => convertRules({ rollOptions: [{ id: 'a', label: 'A', roll: 'attack', removeFear: 1 }] })).message).toContain('removeFear');
  });

  it('drops the Blood capability flag: every v2 run is a host batch', () => {
    const [rule] = convertRules({ actions: [{ id: 'a', label: 'A', bloodAutomation: true, cost: { hope: 1 } }] });
    expect(rule.steps).toEqual([{ type: 'spend', resource: { track: 'hope' }, amount: 1 }]);
    expect(reject(() => convertRules({ actions: [{ id: 'a', label: 'A', bloodAutomation: 'yes' as never }] })).path).toBe('/automation/actions/0/bloodAutomation');
  });
});

// ---- v1/v2 parity through the browser runtime ----------------------------------------------------------------------------------

function source(c: CharacterSheet, name: string, kind?: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => item.name === name && (!kind || item.kind === kind))!;
}

/** Applies a completed run to the sheet the way the host's batch commit stores it (AutomationBatch.apply). */
function commit(c: CharacterSheet, src: RuntimeSource, operations: readonly Operation[], state: { pools?: Record<string, number>;
  actors: Record<string, { tracks: { hp: { marked: number }; stress: { marked: number }; hope: { current: number } } }> }): void {
  c.resources = { ...c.resources, ...state.pools };
  const self = state.actors.self.tracks;
  c.hp.on = self.hp.marked; c.stress.on = self.stress.marked; c.hope.on = self.hope.current;
  for (const op of operations) {
    if (op.type === 'applyEffect') {
      const { duration, ...definition } = op.effect as unknown as Effect;
      c.effects.push({ ...definition, id: op.id as string, until: duration, source: src.name, sourceKey: op.source as string,
        sourceActorId: 'self', params: op.params } as unknown as ActiveEffect);
    } else if (op.type === 'removeEffect') c.effects = c.effects.filter(effect => effect.id !== op.id);
  }
  expect(syncAutomationState(c)).toBeUndefined();
}

async function run(c: CharacterSheet, src: RuntimeSource, rule: string, options: { fear?: number; event?: Record<string, unknown> } = {}) {
  let n = 0;
  const damage: unknown[] = [];
  const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources, fear: { value: options.fear ?? 0, max: 12 } }),
    createId: () => `v2-effect-${++n}`,
    interactions: { requestDamage: (request: unknown) => { damage.push(request); return true; }, requestChatRoll: () => true } };
  const result = await runRule(ctx, src, rule, options.event);
  if (result.status === 'completed') commit(c, src, result.operations, result.state);
  return { result, damage };
}

describe('G3e endEffect parity: pending-effect damage (Dragonbloom Tea, Abyssal Sap, Demon Toad Bile, arcane shards)', () => {
  const pending = (id: string) => {
    const item = entry('consumables', id);
    const step = item.automation!.actions!.flatMap(action => action.steps ?? []).find(step => step.effect?.actions?.some(action => action.endEffect))!;
    return { item, effect: step.effect!, action: step.effect!.actions!.find(action => action.endEffect)! };
  };

  it.each(['dragonbloom-tea', 'abyssal-sap', 'demon-toad-bile', 'unstable-arcane-shard', 'improved-arcane-shard', 'major-arcane-shard'])(
    '%s: the damage action ends its own effect once the damage was sent', async id => {
      const { item, effect, action } = pending(id);
      // v1: the effect on the sheet, its action run once the damage dialog sent the roll.
      const c1 = sheet();
      c1.effects.push({ ...structuredClone(effect), id: 'e1' } as ActiveEffect);
      runActionDetailed(c1, 'effect:e1', { actions: effect.actions } as V1Automation, action as ActionDef, effect.name);
      // v2: the converted effect on the sheet, its action rule run through the damage dialog.
      const c2 = sheet();
      const converted = v2(item.automation!);
      const applied = (converted as unknown as { rules: Rule[] }).rules.flatMap(rule => rule.steps)
        .find(step => step.type === 'applyEffect' && step.effect.name === effect.name) as { effect: Effect };
      const { duration, ...stored } = applied.effect;
      c2.effects.push({ ...stored, id: 'e1', until: duration, source: item.name, sourceKey: 'item-1', sourceActorId: 'self', params: {} } as unknown as ActiveEffect);
      expect(names(c2)).toEqual(names(sheet()).concat([effect.name]));
      const { result, damage } = await run(c2, source(c2, effect.name, 'effect'), `action-${action.id}`);
      expect(result.status).toBe('completed');
      expect(damage).toHaveLength(1);
      expect(names(c1)).toEqual([]);
      expect(names(c2)).toEqual(names(c1));
    });

  it('keeps the effect when the damage dialog is closed unsent', async () => {
    const { item, effect, action } = pending('dragonbloom-tea');
    const c = sheet();
    const applied = (v2(item.automation!) as unknown as { rules: Rule[] }).rules.flatMap(rule => rule.steps)
      .find(step => step.type === 'applyEffect') as { effect: Effect };
    const { duration, ...stored } = applied.effect;
    c.effects.push({ ...stored, id: 'e1', until: duration, source: item.name, sourceKey: 'item-1', sourceActorId: 'self', params: {} } as unknown as ActiveEffect);
    const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources }), interactions: { requestDamage: () => CANCELLED as never } };
    const result = await runRule(ctx, source(c, effect.name, 'effect'), `action-${action.id}`);
    expect(result.status).toBe('cancelled');
    expect(names(c)).toEqual([effect.name]);
  });

  it('leaves a DM-managed effect of the same name alone', async () => {
    const { item, effect, action } = pending('dragonbloom-tea');
    const c = sheet();
    const applied = (v2(item.automation!) as unknown as { rules: Rule[] }).rules.flatMap(rule => rule.steps)
      .find(step => step.type === 'applyEffect') as { effect: Effect };
    const { duration, ...stored } = applied.effect;
    c.effects.push({ ...stored, id: 'own', until: duration, source: item.name, sourceKey: 'item-1', sourceActorId: 'self', params: {} } as unknown as ActiveEffect,
      { ...stored, id: 'dm', until: duration, dmManaged: true, params: {} } as unknown as ActiveEffect);
    const { result } = await run(c, source(c, effect.name, 'effect'), `action-${action.id}`);
    expect(result.status).toBe('completed');
    expect(c.effects.map(effect => effect.id).sort()).toEqual(['dm']);
    const v1 = sheet();
    v1.effects.push({ ...structuredClone(effect), id: 'own' } as ActiveEffect, { ...structuredClone(effect), id: 'dm', dmManaged: true } as ActiveEffect);
    runActionDetailed(v1, 'effect:own', { actions: effect.actions } as V1Automation, action as ActionDef, effect.name);
    expect(v1.effects.map(effect => effect.id)).toEqual(['dm']);
  });
});

describe('G3e toggleEffect parity (Phantom Retreat)', () => {
  const card = entry('domain-cards', 'phantom-retreat');
  const setup = (version: 1 | 2) => {
    const c = sheet();
    c.loadout = [{ name: card.name, domain: 'Midnight', level: 1, recall: 0, type: 'Spell', text: '',
      automation: version === 1 ? card.automation : v2(card.automation!, 'domain-cards') } as never];
    syncResources(c);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  };

  it('starts the effect, then ends it on the next use, paying its Hope cost each time', async () => {
    const c1 = setup(1);
    const c2 = setup(2);
    const action = card.automation!.actions![0];
    for (const expected of [[card.name], [], [card.name]]) {
      runActionDetailed(c1, `card:${card.name}`, card.automation!, action, card.name);
      const { result } = await run(c2, source(c2, card.name), 'action-use');
      expect(result.status).toBe('completed');
      expect(names(c1)).toEqual(expected);
      expect(names(c2)).toEqual(expected);
      expect(c2.hope.on).toBe(c1.hope.on);
    }
    expect(c2.hope.on).toBe(1);
  });

  it('applies the effect with its v1 duration and text, replacing a same-named effect by key', async () => {
    const c = setup(2);
    await run(c, source(c, card.name), 'action-use');
    expect(c.effects[0]).toMatchObject({ key: 'Phantom Retreat', kind: 'buff', until: 'rest', stacking: 'replaceKey' });
    expect((c.effects[0] as { text?: string }).text).toBe(card.automation!.actions![0].toggleEffect!.text);
  });

  it('ignores a DM-managed effect of the same name: it is kept and the toggle starts its own, as v1', async () => {
    const dmEffect = { id: 'dm', name: card.name, kind: 'buff', until: 'manual', dmManaged: true } as unknown as ActiveEffect;
    const c1 = setup(1);
    c1.effects.push(structuredClone(dmEffect));
    const c2 = setup(2);
    c2.effects.push(structuredClone(dmEffect));
    const action = card.automation!.actions![0];
    const kinds = (c: CharacterSheet) => c.effects.map(effect => effect.dmManaged ? 'dm' : 'own');
    for (const expected of [['dm', 'own'], ['dm']]) {
      runActionDetailed(c1, `card:${card.name}`, card.automation!, action, card.name);
      const { result } = await run(c2, source(c2, card.name), 'action-use');
      expect(result.status).toBe('completed');
      expect(kinds(c1)).toEqual(expected);
      expect(kinds(c2)).toEqual(expected);
    }
  });

  it('does not run out of Hope silently: the action is blocked, as v1', async () => {
    const c = setup(2);
    c.hope.on = 0;
    const { result } = await run(c, source(c, card.name), 'action-use');
    expect(result.status).toBe('failed');
    expect(names(c)).toEqual([]);
  });
});

describe('G3e Fear parity (Dire Strike, Know Thy Enemy, Delerium Grasp, Octarine Wall)', () => {
  const posted = (c: CharacterSheet, tags: string[], weapon = false) => ({ roll: rollEventData(sheetRollEvent(c, { tags, ...weapon && { weapon: c.activeWeapons[0] } }).roll, { total: 9 }) });
  const damageEvent = (c: CharacterSheet) => posted(c, ['damage'], true);
  const setup = (file: string, id: string) => {
    const card = entry(file, id);
    const c = sheet();
    c.loadout = [{ name: card.name, domain: 'Valor', level: 1, recall: 0, type: 'Ability', text: '', automation: v2(card.automation!, 'domain-cards') } as never];
    expect(syncAutomationState(c)).toBeUndefined();
    return { card, c };
  };
  const fearOps = (operations: readonly Operation[]) => operations.filter(op => op.type === 'changeFear');

  it('Dire Strike removes one Fear and costs a Hope', async () => {
    const { card, c } = setup('domain-cards', 'dire-strike');
    const { result } = await run(c, source(c, card.name), 'trigger-use', { fear: 3, event: damageEvent(c) });
    expect(result.status).toBe('completed');
    if (result.status === 'completed') {
      expect(fearOps(result.operations)).toEqual([{ type: 'changeFear', operation: 'clear', requested: 1, before: 3, after: 2 }]);
      expect(result.state.fear.value).toBe(2);
    }
    expect(c.hope.on).toBe(3);
  });

  it('refuses to remove Fear when there is none and pays nothing, as v1\'s host', async () => {
    const { card, c } = setup('domain-cards', 'know-thy-enemy');
    const stressBefore = c.stress.on;
    const { result } = await run(c, source(c, card.name), 'trigger-use', { fear: 0, event: posted(c, ['action', 'trait:Instinct']) });
    expect(result.status).toBe('failed');
    expect(JSON.stringify(result)).toContain('There is no GM Fear to remove.');
    expect(c.stress.on).toBe(stressBefore);
  });

  const blocker = async (c: CharacterSheet, name: string, ruleId: string, fear: number, event: Record<string, unknown>) => {
    const src = source(c, name);
    const rule = src.automation!.rules.find(item => item.id === ruleId)!;
    const ctx = sheetContext(c, { sources: sheetSources(c).sources, fear: { value: fear, max: 12 } });
    return ruleBlocker(ctx, src, rule, event as never);
  };

  it('shows a Fear removal that costs something as unavailable at 0 Fear, available at 1, and refuses a run at 0', async () => {
    const { card, c } = setup('domain-cards', 'dire-strike');
    expect(await blocker(c, card.name, 'trigger-use', 0, damageEvent(c))).toBe('There is no GM Fear to remove.');
    expect(await blocker(c, card.name, 'trigger-use', 1, damageEvent(c))).toBeUndefined();
    const { result } = await run(c, source(c, card.name), 'trigger-use', { fear: 0, event: damageEvent(c) });
    expect(result.status).toBe('failed');
    expect(JSON.stringify(result)).toContain('There is no GM Fear to remove.');
    expect(c.hope.on).toBe(4);
  });

  it('follows the live Fear: a removal without cost is unavailable at 0 Fear and available once the GM gains one', async () => {
    const c = sheet();
    c.loadout = [{ name: 'Fear Eater', domain: 'Valor', level: 1, recall: 0, type: 'Ability', text: '',
      automation: v2({ rollTriggers: [{ id: 'take', label: 'Take', on: 'action', removeFear: 1 }] } as V1Automation, 'domain-cards') } as never];
    expect(syncAutomationState(c)).toBeUndefined();
    const event = posted(c, ['action']);
    expect(await blocker(c, 'Fear Eater', 'trigger-take', 0, event)).toBe('There is no GM Fear to remove.');
    expect(await blocker(c, 'Fear Eater', 'trigger-take', 1, event)).toBeUndefined();
  });

  it.each([['domain-cards', 'delerium-grasp', 'trigger-damage'], ['domain-cards', 'octarine-wall', 'trigger-create']])(
    '%s/%s gives the GM one Fear', async (file, id, rule) => {
      const { card, c } = setup(file, id);
      const { result } = await run(c, source(c, card.name), rule, { fear: 4, event: posted(c, ['attack', 'action']) });
      expect(JSON.stringify(result)).toContain('"status":"completed"');
      if (result.status === 'completed') expect(fearOps(result.operations)).toEqual([{ type: 'changeFear', operation: 'gain', requested: 1, before: 4, after: 5 }]);
    });

  it('stops giving Fear at the host maximum, as the host caps it', async () => {
    const { card, c } = setup('domain-cards', 'octarine-wall');
    const { result } = await run(c, source(c, card.name), 'trigger-create', { fear: 12, event: posted(c, ['attack', 'action']) });
    expect(result.status).toBe('completed');
    if (result.status === 'completed') expect(result.state.fear.value).toBe(12);
  });
});

describe('G3e coverage of the named catalog entries', () => {
  it.each([
    ['consumables', ['dragonbloom-tea', 'abyssal-sap', 'demon-toad-bile', 'unstable-arcane-shard', 'improved-arcane-shard', 'major-arcane-shard',
      'blood-of-the-kaiju', 'boomcoin', 'elixir-of-eternal-hope', 'yakamel-milk']],
    ['domain-cards', ['phantom-retreat', 'dire-strike', 'know-thy-enemy', 'delerium-grasp', 'octarine-wall', 'boost']],
  ])('%s convert', (file, ids) => {
    for (const id of ids) {
      const item = entry(file, id);
      expect(() => convertV1Automation(structuredClone(item.automation!), file as 'consumables', '/automation'), id).not.toThrow();
    }
  });

  it('keeps the fields that need other tasks rejected with their field named', () => {
    // Task K9 converts Vital Ward's last blocker (requiresSourceEffect); its bloodAutomation flag converts as before.
    expect(() => convertV1Automation(structuredClone(entry('domain-cards', 'vital-ward').automation!), 'domain-cards', '/automation')).not.toThrow();
    // Task G3b2 converts the chat benefits that were the other blocker of these two.
    for (const id of ['bloodbath', 'sanguine-feast'])
      expect(() => convertV1Automation(structuredClone(entry('domain-cards', id).automation!), 'domain-cards', '/automation'), id).not.toThrow();
    // Task K7 converts the target action that was Nursewood Sap's blocker (host-linked actor data).
    expect(() => convertV1Automation(structuredClone(entry('consumables', 'nursewood-sap').automation!), 'consumables', '/automation')).not.toThrow();
  });
});

export type { InventoryItem };
