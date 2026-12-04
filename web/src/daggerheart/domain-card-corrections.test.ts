// The archived v1 domain-card data checks. The cases that played the cards through the v1 engine (actions, roll options,
// triggers, uses, v1 modifiers and mitigation) were retired with it (task M2).
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { maximizeDamageDie, maximizableDamageDice } from './engine';
import type { Automation } from '../automation-v2/v1-types';

const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));

function rules(id: string, spell?: string): Automation {
  const entry = catalog.entries.find((card) => card.id === id);
  const automation = spell ? entry?.spells?.find((item) => item.name === spell)?.automation : entry?.automation;
  if (!automation) throw new Error(`Missing automation for ${id}${spell ? `/${spell}` : ''}`);
  return automation;
}

describe('domain-card cost and limit corrections', () => {
  it('uses the printed grimoire difficulties and tracks Runic Lock on success', () => {
    for (const [book, spell, difficulty] of [
      ['book-of-grynn', 'Wall of Flame', 15], ['book-of-ronin', 'Transform', 15],
      ['book-of-sitil', 'Illusion', 14], ['book-of-tyfar', 'Mysterious Mist', 13],
      ['book-of-vagras', 'Arcane Door', 13], ['book-of-yarrow', 'Timejammer', 18],
    ] as const) expect(rules(book, spell).spellcastDifficulty).toBe(difficulty);
    expect(rules('book-of-vagras', 'Runic Lock')).toMatchObject({
      spellcastDifficulty: 15, automaticRestUse: true, uses: { max: 1, per: 'rest' },
    });
  });

  it('offers Critical Inspiration as mutually exclusive ally benefits', () => {
    const action = rules('critical-inspiration').actions![0];
    expect(action.chatBenefits).toHaveLength(2);
    expect(action.chatBenefits?.map(b => b.steps?.[0].resource)).toEqual(['stress', 'hope']);
    expect(rules('critical-inspiration').uses).toEqual({ max: 1, per: 'rest' });
  });

  it('charges Safe Haven when casting for a rest, not when an ally enters it', () => {
    const automation = rules('safe-haven');
    expect(automation.actions![0].cost?.hope).toBe(2);
    expect(automation.rest?.passives?.[0].extraMoves).toBe(1);
    expect(automation.rest?.passives?.[0]).toMatchObject({ castBeforeRest: 'use', cost: { hope: 2 } });
    expect(automation.actions?.[0].chatBenefits?.[0]).toMatchObject({ id: 'enter', steps: [{ op: 'effect' }] });
    expect((automation.actions?.[0].chatBenefits?.[0] as unknown as { cost?: unknown }).cost).toBeUndefined();
  });

  it('uses the printed difficulties for additional domain Spellcast rolls', () => {
    for (const [id, difficulty] of [
      ['final-words', 13], ['forest-sprites', 13], ['resurrection', 20],
      ['rift-walker', 15], ['salvation-beam', 16], ['veil-of-night', 13],
    ] as const) {
      expect(rules(id).spellcastDifficulty).toBe(difficulty);
    }
  });

  it('maximizes exactly one die while preserving mixed dice and keep-highest pools', () => {
    expect(maximizableDamageDice('2d8kh1+1d6+3')).toEqual([{ index: 0, sides: 8 }, { index: 1, sides: 8 }, { index: 2, sides: 6 }]);
    expect(maximizeDamageDie('2d8kh1+1d6+3', 1)).toBe('1d8kh0+8+1d6+3');
    expect(maximizeDamageDie('2d8kh1+1d6+3', 2)).toBe('2d8kh1+6+3');
    expect(() => maximizeDamageDie('1d8-1d6', 1)).toThrow();
  });

  it('does not impose a generic per-rest limit on Banish', () => {
    const automation = rules('banish');
    expect(automation.uses).toBeUndefined();
    expect(automation.conditionalRollTriggers?.[0]).toMatchObject({ on: 'card:Banish', banishDifficulty: true });
  });

  // The v1 data left A Soldier’s Bond manual; the user automated it in the catalog editor (v2, no v1 original), so it is not checked here.
  it('offers Battle Cry benefits without affecting the source', () => {
    const automation = rules('battle-cry');
    const action = automation.actions![0];
    expect(automation.uses).toEqual({ max: 1, per: 'longRest' });
    expect(action.steps).toBeUndefined();
    expect(action.chatBenefits).toEqual([{
      id: 'battle-cry',
      label: 'If you can hear the cry: clear 1 Stress and gain 1 Hope',
      steps: [
        { op: 'clear', resource: 'stress', amount: 1 },
        { op: 'gain', resource: 'hope', amount: 1 },
      ],
    }]);
  });

  it('keeps comprehensive nested spell automation and targets one actor for protective buffs', () => {
    expect(rules('book-of-exota', 'Repudiate')).toMatchObject({
      uses: { max: 1, per: 'rest' },
      actions: [{ id: 'reaction', usesSource: false, actionRoll: { trait: 'spellcast', reaction: true } }],
      conditionalRollTriggers: [{ id: 'stop', on: 'featureAction:card:Book of Exota/Repudiate:reaction' }],
    });
    expect(rules('book-of-exota', 'Create Construct').actions?.map(action => action.id)).toEqual(['summon', 'command', 'end']);
    expect(rules('book-of-korvax', 'Recant').actions?.[0]).toMatchObject({
      cost: { hope: 1 }, report: { text: expect.stringContaining('Reaction (15)') },
    });
    expect(rules('book-of-ronin', 'Eternal Enervation')).toMatchObject({
      uses: { max: 1, per: 'longRest' },
      actions: [{ id: 'cast', actionRoll: { trait: 'spellcast' } }],
    });

    expect(rules('book-of-ava', 'Tava’s Armor').actions?.[0]).toMatchObject({
      target: 'anyActor',
      cost: { hope: 1 },
      steps: [{ op: 'effect', effect: { modifiers: [{ stat: 'armorScore', value: 1 }] } }],
      report: { text: expect.stringContaining('+1 Armor Score') },
    });
    expect(rules('book-of-sitil', 'Parallela').actions?.[0]).toMatchObject({
      target: 'anyActor',
      cost: { hope: 2 },
      steps: [{ op: 'effect', effect: { rollOptions: [{
        roll: 'attack', defaultOn: true, endEffect: 'Parallela',
        description: expect.stringContaining('no numerical bonus'),
      }] } }],
      report: { text: expect.stringContaining('one additional target') },
    });
    expect(rules('shield-aura').actions?.[0]).toMatchObject({
      target: 'anyActor',
      cost: { stress: 1 },
      steps: [{ op: 'effect', effect: {
        exclusiveSource: true,
        text: expect.stringContaining('one additional threshold'),
        mitigation: [{ armorSeverity: 1, endEffectIfNoHp: 'Shield Aura' }],
      } }],
    });
    expect(rules('book-of-yarrow', 'Magic Immunity').actions?.[0]).toMatchObject({
      cost: { hope: 5 },
      steps: [{ op: 'effect', effect: {
        until: 'rest',
        text: 'Immune to magic damage until your next rest.',
        mitigation: [{ passive: true, when: { type: 'magic' }, negate: true }],
      } }],
    });
  });

  it('configures successful spell results, rest uses, and table-facing reports', () => {
    expect(rules('book-of-ava', 'Ice Spike').conditionalRollTriggers?.[0]).toMatchObject({
      on: 'card:Ice Spike', successIfKnown: true, damage: { dice: 'd6', type: 'physical' },
    });

    const rune = rules('book-of-korvax', 'Rune Circle').actions!;
    expect(rune[0]).toMatchObject({ cost: { stress: 1 }, report: { text: expect.stringContaining('circle is active') } });
    expect(rune[0].damage).toBeUndefined();
    expect(rune[1]).toMatchObject({ damage: { dice: '2d12+4', fixed: true, type: 'magic' }, report: { text: expect.stringContaining('knocked back') } });

    const flame = rules('book-of-grynn', 'Wall of Flame');
    expect(flame.actions?.[0].damage).toMatchObject({ dice: '4d10+3', fixed: true, type: 'magic' });
    expect(flame.conditionalRollTriggers?.[0]).toMatchObject({
      id: 'damage', on: 'card:Wall of Flame', successIfKnown: true,
      damage: { dice: '4d10+3', fixed: true, type: 'magic' },
    });

    const manifest = rules('manifest-wall');
    expect(manifest.actions).toBeUndefined();
    expect(manifest.uses).toEqual({ max: 1, per: 'rest' });
    expect(manifest.conditionalRollTriggers?.[0]).toMatchObject({
      on: 'card:Manifest Wall', successIfKnown: true, cost: { hope: 1 },
      report: { text: expect.stringContaining('create the wall') },
    });

    const octarine = rules('octarine-wall');
    expect(octarine.actions?.[0].usesSource).toBe(false);
    expect(octarine.actions?.[0].damage).toMatchObject({ dice: 'd12', type: 'magic' });
    expect(octarine.conditionalRollTriggers?.[0]).toMatchObject({
      id: 'create', on: 'card:Octarine Wall', successIfKnown: true, giveFear: 1,
      chatDamage: { dice: 'd12', type: 'magic' },
      report: { text: expect.stringContaining('1 Fear') },
    });

    const teleport = rules('teleport');
    expect(teleport).toMatchObject({ automaticRestUse: true, uses: { max: 1, per: 'longRest' } });
    expect(teleport.actions).toBeUndefined();
  });

  it('keeps Grace-Touched passive-only and reports automatic Inspiration pool benefits', () => {
    const grace = rules('grace-touched');
    expect(grace.conditionalActions).toBeUndefined();
    expect(grace.conditionalRollTriggers?.[0]).toMatchObject({
      on: 'damage', loadoutDomain: { domain: 'Grace', min: 4 },
    });

    const inspiration = rules('inspirational-words');
    expect(inspiration.resources?.[0]).toMatchObject({ resetOn: 'longRest', resetValue: '@total_presence' });
    expect(inspiration.actions?.map(action => action.id)).toEqual(['give']);
    expect(inspiration.actions?.[0].chatBenefits?.map(benefit => benefit.report?.text)).toEqual([
      'The ally clears 1 Stress.',
      'The ally clears 1 Hit Point.',
      'The ally gains 1 Hope.',
    ]);
  });

  it('configures rest-limited and marked-HP card results without generic buttons', () => {
    const troublemaker = rules('troublemaker');
    expect(troublemaker.uses).toEqual({ max: 1, per: 'rest' });
    expect(troublemaker.actions?.[0]).toMatchObject({
      usesSource: false, actionRoll: { trait: 'Presence' },
    });
    expect(troublemaker.conditionalRollTriggers?.[0]).toMatchObject({
      id: 'stress', on: 'featureAction:card:Troublemaker:use', successIfKnown: true,
      sendRoll: { dice: '@total_proficiencyd4kh1' },
      report: { text: expect.stringContaining('{result}') },
    });

    const deflection = rules('book-of-grynn', 'Arcane Deflection');
    expect(deflection.uses).toEqual({ max: 1, per: 'longRest' });
    expect(deflection.mitigation?.[0]).toMatchObject({
      uses: 'source', cost: { hope: 1 }, negate: true,
    });

    const wave = rules('disintegration-wave');
    expect(wave.uses).toEqual({ max: 1, per: 'longRest' });
    expect(wave.automaticRestUse).toBe(true);
    expect(wave.actions).toBeUndefined();
    expect(wave.conditionalRollTriggers?.[0]).toMatchObject({
      on: 'card:Disintegration Wave', successIfKnown: true,
      repeatable: true, usesSource: false, cost: { stress: 1 },
      report: { text: expect.stringContaining('repeat this option once per target') },
    });

    const charisma = rules('endless-charisma').conditionalRollTriggers!;
    expect(charisma).toMatchObject([
      { id: 'hope', on: 'trait', excludeRolls: ['reaction', 'attack'], cost: { hope: 1 }, rerollDualityDie: 'hope' },
      { id: 'fear', on: 'trait', excludeRolls: ['reaction', 'attack'], cost: { hope: 1 }, rerollDualityDie: 'fear' },
    ]);

    const upstaged = rules('never-upstaged');
    expect(upstaged.resources?.[0]).toMatchObject({ resetOn: 'rest' });
    expect(upstaged.mitigation?.[0]).toMatchObject({
      markedHpOnly: true, cost: { stress: 1 }, gainTokens: { resource: 'upstaged', perHp: 1 },
    });
    expect(upstaged.rollOptions?.[0]).toMatchObject({
      defaultOn: true, resourceMultiplier: { resource: 'upstaged', value: 5 },
      steps: [{ op: 'clear', resource: 'upstaged', amount: 'all' }],
    });
  });
});
