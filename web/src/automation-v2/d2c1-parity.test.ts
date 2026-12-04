// D2-c1: converter, validator and runtime behavior of the outgoing damage configuration (mechanical parity).
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from './diagnostics';
import { convertV1Automation, convertV1Catalog } from './convert-v1';
import { emptyBeforeRollFold, foldBeforeRoll, outgoingDamageSettings } from './surfaces';
import type { Automation, Rule, Step } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from './test-texts';

const convert = (automation: unknown, category: 'classes' | 'weapons' = 'classes'): Automation =>
  convertV1Automation(automation, category, '/automation');

const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

describe('D2-c1 outgoing damage conversion', () => {
  it('converts every damage-side option field into one outgoingDamage step beside its roll modifier', () => {
    const option = rule(convert({ rollOptions: [{ id: 'all', label: 'All', roll: 'damage', proficiency: 2, damageDie: 20, multiplier: 2,
      magicDamage: true, value: 3 }] }), 'option-all');
    expect(option.steps).toEqual([{ type: 'rollModifier', value: 3 },
      { type: 'outgoingDamage', proficiency: 2, damageDie: 20, multiplier: 2, magic: true }]);
  });

  it('adds no step when v1 had nothing to apply (magicDamage false)', () => {
    expect(rule(convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', magicDamage: false, value: 1 }] }), 'option-a').steps)
      .toEqual([{ type: 'rollModifier', value: 1 }]);
  });

  it.each([
    ['proficiency', 0], ['proficiency', 1.5], ['proficiency', -1], ['proficiency', 101],
    ['damageDie', 1], ['damageDie', 20.5], ['damageDie', 1001], ['multiplier', 3], ['multiplier', 1],
  ])('rejects %s %s because v1 applied it differently', (field, value) => {
    expect(reason(() => convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', [field]: value }] }))).toContain(`/rollOptions/0/${field}`);
  });

  it('converts maximizeDie into the outgoingDamage setting and secondaryWeaponDie into a gated Secondary-weapon die', () => {
    const converted = convert({ rollOptions: [{ id: 'm', label: 'M', roll: 'damage', maximizeDie: true },
      { id: 's', label: 'S', roll: 'damage', secondaryWeaponDie: true, value: 1 }] });
    expect(rule(converted, 'option-m').steps).toContainEqual({ type: 'outgoingDamage', maximizeDie: true });
    expect(rule(converted, 'option-s').condition).toEqual({ expr: '(weaponDie("secondary") > 0)' });
    expect(rule(converted, 'option-s').steps[0]).toEqual({ type: 'rollModifier', value: 1, dice: { count: 1, sides: { expr: 'weaponDie("secondary")' } } });
  });

  it('gates magicOnly options and triggers on event.roll.magic, and rejects the forms v1 reads differently', () => {
    const converted = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', magicOnly: true, value: 1 }],
      rollTriggers: [{ id: 'b', label: 'B', on: 'damage', magicOnly: true }] });
    expect(rule(converted, 'option-a').condition).toEqual({ expr: '(event.roll.magic)' });
    expect(rule(converted, 'trigger-b').condition).toEqual({ expr: '(event.roll.magic)' });
    expect(reason(() => convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'attack', magicOnly: true }] }))).toContain('/rollOptions/0/magicOnly');
    expect(reason(() => convert({ actions: [{ id: 'a', label: 'A', magicOnly: true }] }))).toContain('/actions/0/magicOnly');
  });

  it('combines magicOnly with the other gates of the same row', () => {
    const converted = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', magicOnly: true, requiresEffect: 'Charged', value: 10 }] });
    expect(rule(converted, 'option-a').condition).toEqual({ expr: '(hasEffect("Charged")) && (event.roll.magic)' });
  });
});

describe('D2-c1 outgoingDamage validation and folding', () => {
  const catalogWith = (step: Record<string, unknown>, trigger: Record<string, unknown> = { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' }) => ({
    format: 'dmmap-daggerheart', version: 2, category: 'classes',
    entries: [{ id: 'x', name: 'X', automation: withTexts({ rules: [{ id: 'r', label: 'R', trigger, steps: [step] }] } as Automation, 'X') }] });

  it('accepts a before-roll step and rejects empty, doubled, out-of-range and misplaced forms', () => {
    expect(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 1 }))).not.toThrow();
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage' })))).toContain('rules/0/steps/0');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', multiplier: 3 })))).toContain('multiplier');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 0 })))).toContain('proficiency');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', damageDie: 1 })))).toContain('damageDie');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', magic: false })))).toContain('magic');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 1 },
      { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' })))).toContain('before-roll');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 1 }, { type: 'passive' })))).toContain('outgoingDamage');
  });

  it('reads the constant settings of a rule and folds them from a run in selection order', () => {
    const steps: Step[] = [{ type: 'rollModifier', value: 0 }, { type: 'outgoingDamage', proficiency: 1, multiplier: 2 }];
    const view = { id: 'option-a', label: 'A', texts: { doubled: 'A' }, trigger: { type: 'roll' as const, phase: 'before' as const, on: 'damage' as const,
      activation: 'optional' as const }, steps };
    expect(outgoingDamageSettings(view, 'Label')).toEqual({ label: 'Label', proficiency: 1, multiplier: 2, doubled: 'A' });
    expect(outgoingDamageSettings({ ...view, steps: [] }, 'Label')).toBeUndefined();
    const fold = emptyBeforeRollFold();
    expect(foldBeforeRoll(fold, [{ type: 'outgoingDamage', source: 's', proficiency: 1 }, { type: 'outgoingDamage', source: 't', damageDie: 20, magic: true }],
      'Label', false)).toBeUndefined();
  });

  it('converts a whole catalog through the public converter', () => {
    const catalog = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [{ id: 'x', name: 'X',
      automation: { rollOptions: [{ id: 'a', label: 'A', roll: 'damage', multiplier: 2 }] } }] });
    expect(rule(catalog.entries[0].automation as Automation, 'option-a').steps).toContainEqual({ type: 'outgoingDamage', multiplier: 2 });
  });
});

// ---- requestChatRoll (ActionDef.sendRoll) ----------------------------------------------------------------------------------------------

import { runRule, type ChatRollRequest, type RuntimeContext, type RuntimeSource, type WorkflowState } from './runtime';
import type { ActorSnapshot } from './evaluate';

const traits = { Agility: 2, Strength: 0, Finesse: 0, Instinct: 1, Presence: 0, Knowledge: 3 };
const hero: ActorSnapshot = { id: 'hero', name: 'Hero', level: 5, tier: 3, base: { proficiency: 2, spellcast: 0, traits },
  stats: { proficiency: 3, spellcast: 0, evasion: 11, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 0, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 1, max: 3 }, hope: { current: 3, max: 6 } }, effects: [] };

function chatContext(requests: ChatRollRequest[], answer: boolean | 'cancel' = true, interactions = true): RuntimeContext {
  const state: WorkflowState = { actors: { hero: structuredClone(hero) }, fear: { value: 0, max: 12 }, sources: {}, quantities: {} };
  return { actor: 'hero', character: { class: 'Wizard', subclass: '', ancestries: [], community: '' }, state,
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false, loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    ...interactions && { interactions: { requestChatRoll: request => { requests.push(request); return answer === 'cancel' ? Symbol.for('x') as never : answer; } } } };
}

const chatSource = (step: Step): RuntimeSource => {
  const automation: Automation = { rules: [{ id: 'act', label: 'Act', trigger: { type: 'action' }, steps: [step,
    { type: 'spend', resource: { track: 'stress' }, amount: 1 }] }] };
  withTexts(automation, 'Source');
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'src', name: 'Source', automation }] });
  return { key: 'src-1', kind: 'feature', id: 'src', name: 'Source', category: 'classes', automation, inventory: false };
};

describe('D2-c1 requestChatRoll runtime', () => {
  const step: Step = { type: 'requestChatRoll', label: 'Defend', count: { expr: 'actor.stats.proficiency' }, sides: 6, keep: 1,
    base: { label: 'Evasion', value: { expr: 'actor.stats.evasion' } } };

  it('asks the roll owner once, before later spends, and records an operation without a result', async () => {
    const requests: ChatRollRequest[] = [];
    const result = await runRule(chatContext(requests), chatSource(step), 'act');
    expect(requests).toEqual([{ label: 'Defend', count: 3, sides: 6, keep: 1, base: { label: 'Evasion', value: 11 }, origin: { source: 'src-1', rule: 'act' } }]);
    expect(result.status).toBe('completed');
    if (result.status === 'completed') expect(result.operations.map(op => op.type)).toEqual(['requestChatRoll', 'spend']);
  });

  it('cancels the whole run when the roll owner cancels, and fails without a provider or a sent roll', async () => {
    const requests: ChatRollRequest[] = [];
    expect((await runRule(chatContext(requests, false), chatSource(step), 'act')).status).toBe('failed');
    expect((await runRule(chatContext(requests, true, false), chatSource(step), 'act')).status).toBe('failed');
  });

  it('is unavailable below the minimum count with the configured message, before asking anything', async () => {
    const requests: ChatRollRequest[] = [];
    const result = await runRule(chatContext(requests), chatSource({ type: 'requestChatRoll', label: 'Commune', count: { expr: 'actor.base.spellcast' },
      sides: 6, minimumCount: 1, unavailable: 'Requires a positive Spellcast trait to roll dice' }), 'act');
    expect(requests).toEqual([]);
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: 'Requires a positive Spellcast trait to roll dice' }] });
  });

  it('rejects a count outside 0-1000 and an invalid roll in a before-roll rule', () => {
    const catalog = (steps: Step[], trigger: Rule['trigger'] = { type: 'action' }) => ({ format: 'dmmap-daggerheart', version: 2, category: 'classes',
      entries: [{ id: 'x', name: 'X', automation: withTexts({ rules: [{ id: 'r', label: 'R', trigger, steps }] } as Automation, 'X') }] });
    expect(reason(() => validateCatalog(catalog([{ type: 'requestChatRoll', label: 'A', count: 2, sides: 1 }])))).toContain('steps/0');
    expect(reason(() => validateCatalog(catalog([{ type: 'requestChatRoll', label: 'A', count: 2, keep: 1 }])))).toContain('keep');
    expect(reason(() => validateCatalog(catalog([{ type: 'requestChatRoll', label: 'A', count: 2 }],
      { type: 'roll', phase: 'before', on: 'attack', activation: 'optional' })))).toContain('before-roll');
    expect(() => validateCatalog(catalog([{ type: 'requestChatRoll', label: 'A', count: 2, sides: 6, keep: 1, minimumCount: 1, unavailable: 'No' }]))).not.toThrow();
  });
});
