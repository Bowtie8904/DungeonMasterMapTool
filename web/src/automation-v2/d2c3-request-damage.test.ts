// D2-c3: the `requestDamage` step (ActionDef.damage): conversion, validation diagnostics and runtime.
import { describe, expect, it } from 'vitest';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import type { ActorSnapshot } from './evaluate';
import { CANCELLED, runRule, type DamageRequest, type RuntimeContext, type RuntimeSource, type WorkflowState } from './runtime';
import type { Automation, Rule, Step } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from './test-texts';

const catalog = (steps: Step[], trigger: Rule['trigger'] = { type: 'action' }) => ({ format: 'dmmap-daggerheart', version: 2, category: 'classes',
  entries: [{ id: 'x', name: 'X', automation: withTexts({ rules: [{ id: 'r', label: 'R', trigger, steps }] } as Automation, 'X') }] });

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.code} ${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

const damage = (extra: Partial<Extract<Step, { type: 'requestDamage' }>> = {}): Step => ({ type: 'requestDamage', dice: { count: 1, sides: 8, bonus: 6 }, ...extra });

describe('D2-c3 requestDamage conversion', () => {
  it('converts the damage of an action into one step placed before its spends and uses', () => {
    const automation = convertV1Automation({ actions: [{ id: 'hit', label: 'Hit', cost: { hope: 1 }, uses: { max: 1, per: 'longRest' },
      damage: { dice: 'd8+6', count: 'spellcast', type: 'magic', fixed: true, extraDice: 2 } }] }, 'classes', '/automation');
    expect(automation.rules.find(rule => rule.id === 'action-hit')!.steps.map(step => step.type)).toEqual(['requestDamage', 'spend', 'use']);
    expect(automation.rules.find(rule => rule.id === 'action-hit')!.steps[0]).toEqual({ type: 'requestDamage', dice: { count: 1, sides: 8, bonus: 6 },
      damageType: 'magic', fixed: true, extraDice: 2, spellcastCount: true });
  });

  it('keeps every v1 default: no type, not fixed, no extra dice', () => {
    const automation = convertV1Automation({ actions: [{ id: 'hit', label: 'Hit', damage: { dice: '2d6', extraDice: 0 } }] }, 'classes', '/automation');
    expect(automation.rules[0].steps).toEqual([{ type: 'requestDamage', dice: { count: 2, sides: 6 } }]);
  });
});

describe('D2-c3 requestDamage validation diagnostics', () => {
  const LITERAL = 'requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000';
  it.each([
    [{ ...damage(), dice: { count: 1001, sides: 6 } }, 'schema', 'steps/0/dice/count', 'must be <= 1000'],
    [{ ...damage(), dice: { count: 1, sides: 6, bonus: 1001 } }, 'bounds', 'steps/0/dice', LITERAL],
    [{ ...damage(), dice: { count: 1, sides: { expr: 'actor.tier' } } }, 'bounds', 'steps/0/dice', LITERAL],
    [{ ...damage(), dice: { count: 1, sides: 1 } }, 'schema', 'steps/0/dice/sides', 'must be >= 2'],
    [damage({ extraDice: 0 }), 'schema', 'steps/0/extraDice', 'must be >= 1'],
    [damage({ extraDice: 1001 }), 'schema', 'steps/0/extraDice', 'must be <= 1000'],
    [{ ...damage(), damageType: 'cold' } as unknown as Step, 'schema', 'steps/0/damageType', 'Expected one of ["physical","magic"]'],
    [{ type: 'requestDamage' } as unknown as Step, 'value', 'steps/0/dice', 'requestDamage requires dice or weapon'],
  ] as Array<[Step, string, string, string]>)('reports %j', (step, code, path, message) => {
    const text = reason(() => validateCatalog(catalog([step])));
    expect(text).toContain(`${code} `);
    expect(text).toContain(path);
    expect(text).toContain(message);
  });

  it('rejects the step in a before-roll rule', () => {
    expect(reason(() => validateCatalog(catalog([damage()], { type: 'roll', phase: 'before', on: 'attack', activation: 'optional' }))))
      .toContain('context ');
    expect(reason(() => validateCatalog(catalog([damage()], { type: 'roll', phase: 'before', on: 'attack', activation: 'optional' }))))
      .toContain('requestDamage cannot run in a before-roll rule');
  });

  it('accepts an action, an after-roll rule, an expression dice count and a full configuration', () => {
    expect(() => validateCatalog(catalog([{ type: 'requestDamage', dice: { count: { expr: 'actor.tier' }, sides: 6 } } as Step]))).not.toThrow();
    expect(() => validateCatalog(catalog([damage({ damageType: 'physical', fixed: true, extraDice: 3, spellcastCount: true })]))).not.toThrow();
    expect(() => validateCatalog(catalog([damage()], { type: 'roll', phase: 'after', on: 'attack', activation: 'optional' }))).not.toThrow();
  });
});

// ---- runtime ----------------------------------------------------------------------------------------------------------------------

const traits = { Agility: 2, Strength: 0, Finesse: 0, Instinct: 1, Presence: 0, Knowledge: 3 };
const hero: ActorSnapshot = { id: 'hero', name: 'Hero', level: 5, tier: 3, base: { proficiency: 2, spellcast: 0, traits },
  stats: { proficiency: 3, spellcast: 0, evasion: 11, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 0, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 1, max: 3 }, hope: { current: 3, max: 6 } }, effects: [] };

function context(requests: DamageRequest[], answer: boolean | 'cancel' = true, interactions = true): RuntimeContext {
  const state: WorkflowState = { actors: { hero: structuredClone(hero) }, fear: { value: 0, max: 12 }, sources: {}, quantities: {} };
  return { actor: 'hero', character: { class: 'Wizard', subclass: '', ancestries: [], community: '' }, state,
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false, loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    ...interactions && { interactions: { requestDamage: request => { requests.push(request); return answer === 'cancel' ? CANCELLED : answer; } } } };
}

const source = (step: Step): RuntimeSource => {
  const automation: Automation = { rules: [{ id: 'act', label: 'Act', trigger: { type: 'action' }, steps: [step, { type: 'spend', resource: { track: 'stress' }, amount: 1 }] }] };
  withTexts(automation, 'Source');
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'src', name: 'Source', automation }] });
  return { key: 'src-1', kind: 'feature', id: 'src', name: 'Source', category: 'classes', automation, inventory: false };
};

describe('D2-c3 requestDamage runtime', () => {
  it('asks the roll owner once, before later spends, and records an operation without a result', async () => {
    const requests: DamageRequest[] = [];
    const result = await runRule(context(requests), source(damage({ damageType: 'magic', spellcastCount: true })), 'act');
    expect(requests).toEqual([{ dice: { count: 1, sides: 8, bonus: 6 }, damageType: 'magic', spellcastCount: true, origin: { source: 'src-1', rule: 'act' } }]);
    expect(result.status).toBe('completed');
    if (result.status === 'completed') {
      expect(result.operations.map(op => op.type)).toEqual(['requestDamage', 'spend']);
      expect(result.operations[0]).toEqual({ type: 'requestDamage', dice: { count: 1, sides: 8, bonus: 6 }, damageType: 'magic', spellcastCount: true });
    }
  });

  it('cancels the whole run when the dialog is closed, and fails without a provider or an unsent roll', async () => {
    const requests: DamageRequest[] = [];
    const cancelled = await runRule(context(requests, 'cancel'), source(damage()), 'act');
    expect(cancelled.status).toBe('cancelled');
    expect((await runRule(context(requests, false), source(damage()), 'act')).status).toBe('failed');
    expect((await runRule(context(requests, true, false), source(damage()), 'act')).status).toBe('failed');
  });
});
