import { describe, expect, it } from 'vitest';
import { loadCatalog } from './catalog';
import { CatalogValidationError } from './diagnostics';
import type { Automation, Signature } from './schema';
import { withTexts } from '../test-support/automation-texts';

const catalog = (rules: unknown[]) => ({
  format: 'dmmap-daggerheart', version: 2, category: 'items',
  // Task TX2b: with their required texts.
  entries: [{ id: 'schema-fixture', name: 'Schema fixture', automation: withTexts({ rules } as Automation, 'Schema fixture') }],
});
const passive = { type: 'passive' };
const action = { type: 'action' };

describe('automation v2 schema extensions', () => {
  it('validates typed handler arguments, optional fields, definitions, enums and catalog references', () => {
    const handlers: Record<string, Signature> = {
      configure: { parameters: {
        mode: { enum: ['quiet', 'loud'] },
        note: { optional: 'string' },
        item: { catalog: 'items' },
        effect: { definition: 'effect' },
      } },
    };
    const handlerRule = (mode: string) => ({ id: 'configure', trigger: action, label: 'Configure', steps: [{
      type: 'handler', handler: 'configure', args: {
        mode, item: 'known-item',
        effect: { key: 'ward', name: 'Ward', kind: 'buff', duration: 'manual', stacking: 'stack' },
      },
    }] });
    const input = catalog([handlerRule('quiet')]);
    expect(() => loadCatalog(input, { handlers, catalogs: { items: ['known-item'] } })).not.toThrow();
    expect(() => loadCatalog(input, { handlers, catalogs: { items: ['other-item'] } }))
      .toThrow(expect.objectContaining({ diagnostics: expect.arrayContaining([expect.objectContaining({ code: 'catalog' })]) }));
    expect(() => loadCatalog(catalog([handlerRule('fast')]), { handlers, catalogs: { items: ['known-item'] } }))
      .toThrow(expect.objectContaining({ diagnostics: expect.arrayContaining([expect.objectContaining({ code: 'enum' })]) }));
  });

  it('validates state watches, collected loops, entities, modes, effect endings and configurable steps', () => {
    const input = catalog([
      { id: 'declarations', trigger: passive, steps: [
        { type: 'state', id: 'phase', valueType: { enum: ['ready', 'spent'] }, initial: 'ready' },
        { type: 'state', id: 'values', valueType: { array: 'number', maxItems: 4 }, initial: [1, 2] },
      ] },
      { id: 'watch', trigger: { type: 'watch', condition: { expr: 'state.phase == "ready"' }, edge: 'enter' },
        steps: [{ type: 'setState', state: 'phase', value: 'spent' }] },
      { id: 'workflow', trigger: action, label: 'Run', steps: [
        { type: 'createEntity', kind: 'companion', name: 'Companion', stats: { bond: 1 }, as: 'created' },
        { type: 'selectEntities', prompt: 'Select companion', kind: 'companion', min: 1, max: 1, as: 'selected' },
        { type: 'updateEntity', entity: { expr: 'results.created' }, operation: 'add', stats: { bond: 1 } },
        { type: 'removeEntity', entity: { expr: 'results.created' } },
        { type: 'setMode', group: 'stance', mode: 'guard', effect: {
          key: 'guard', name: 'Guard', kind: 'buff', duration: 'rest', stacking: 'replaceKey',
          ends: [{ event: 'damage.dealt', when: { expr: 'event.damage.amount > 0' }, actor: 'holder' }],
        } },
        { type: 'clearMode', group: 'stance' },
        { type: 'forEach', collection: { expr: 'character.ancestries' }, item: 'ancestry', maxIterations: 2,
          collect: { expr: 'locals.ancestry' }, as: 'ancestryChoices', steps: [] },
        { type: 'branch', condition: { expr: 'sum(state.values) > 0 && coalesce(first(state.values), 0) > 0' },
          then: [{ type: 'changeFear', operation: 'gain', amount: 1 }] },
        { type: 'requestRoll', trait: 'highest', attack: true, reaction: false, difficulty: 12, as: 'attack' },
        { type: 'table', dice: { count: 1, sides: 6 }, outcomes: [
          { min: 1, max: 3, text: 'Low' }, { min: 4, max: 6, text: 'High' },
        ] },
      ] },
    ]);
    expect(() => loadCatalog(input)).not.toThrow();
    expect(() => loadCatalog(catalog([{ id: 'missing', trigger: action, label: 'Missing', steps: [{
      type: 'selectEntities', prompt: 'Select one', kind: 'missing', min: 1, max: 1, as: 'selected',
    }] }]))).toThrow(CatalogValidationError);
  });

  it('checks stable identity functions against the supplied catalog IDs', () => {
    const input = catalog([{ id: 'identity', trigger: action, label: 'Identity', steps: [{
      type: 'branch', condition: { expr: 'equipped("armor", "coat") || hasCard("card-id")' }, then: [],
    }] }]);
    expect(() => loadCatalog(input, { catalogs: { armor: ['coat'], 'domain-cards': ['card-id'] } })).not.toThrow();
    expect(() => loadCatalog(input, { catalogs: { armor: [], 'domain-cards': [] } }))
      .toThrow(CatalogValidationError);
  });
});
