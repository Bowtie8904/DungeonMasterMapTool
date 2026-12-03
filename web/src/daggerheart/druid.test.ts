// The v1 Druid automation (transformBeastform, assumeBeastform, channelElement, activateAura and the v1 Beastform, channel and
// aura effects they applied) was retired with the v1 engine (task M2); the Beastform builder, catalog and the archived v1
// catalog data are still checked here.
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { beastformCatalog, buildBeastform } from './druid';
import { updateCharacterAutomation } from './persist';

const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));
function druid(level = 8) {
  const c = emptyCharacter('Druid');
  Object.assign(c, { className: 'Druid', subclass: 'Warden of the Elements', level });
  c.hp.slots = 6; c.hp.on = 0; c.hope.on = 6; c.stress.slots = 12; c.stress.on = 0; c.proficiency.on = 3;
  c.features = catalog.entries.filter(e => e.id === 'druid' || e.id.startsWith('druid-warden-of-the-elements'))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), source: e.kind === 'class' ? 'Class feature - Druid' : `Subclass ${e.stage} - Warden of the Elements` })));
  return c;
}

describe('Druid automation', () => {
  it('contains all 24 categories', () => {
    expect(beastformCatalog(druid(1))).toHaveLength(24);
  });
  it('builds evolved forms with base features and the specified additive upgrades', () => {
    const c = druid();
    const legendary = buildBeastform(c, { form: 'Legendary Beast', base: 'Pack Predator' }, false).effect;
    expect(legendary.weapon?.damage).toBe('d8+2');
    expect(legendary.modifiers).toContainEqual({ roll: 'damage', value: 6 });
    expect(legendary.modifiers).toContainEqual({ stat: 'trait.Strength', value: 3 });
    expect(legendary.modifiers).toContainEqual({ stat: 'evasion', value: 3 });
    const mythic = buildBeastform(c, { form: 'Mythic Beast', base: 'Powerful Beast' }, false).effect;
    expect(mythic.weapon?.damage).toBe('d12+4');
    expect(mythic.features?.some(f => f.name === 'Rampage')).toBe(true);
    expect(() => buildBeastform(c, { form: 'Legendary Beast', base: 'Powerful Beast' }, false)).toThrow('ordinary');
  });
  it('validates hybrid counts, ordinary categories and distinct selections', () => {
    const c = druid();
    const choice = { form: 'Legendary Hybrid', categories: ['Agile Scout', 'Pack Predator'],
      advantages: ['deceive', 'locate', 'sneak', 'attack'], features: ['Agile', 'Pack Hunting'] };
    expect(() => buildBeastform(c, { ...choice, features: ['Agile', 'Agile'] }, false)).toThrow('different features');
    expect(() => buildBeastform(c, { ...choice, categories: ['Agile Scout', 'Agile Scout'] }, false)).toThrow('different ordinary');
    expect(() => buildBeastform(c, { ...choice, categories: ['Legendary Beast', 'Pack Predator'] }, false)).toThrow('ordinary');
  });
  it('refreshes legacy elemental lists without duplicate names or resetting uses', () => {
    const c = druid();
    c.features = c.features.filter(f => !f.name.includes(':'));
    c.features.push({ name: 'Fire', source: 'Subclass foundation - Warden of the Elements', text: 'Old combined list' });
    c.usage['feat:Elemental Aura'] = { used: 1, per: 'rest' };
    updateCharacterAutomation(c, [catalog]); updateCharacterAutomation(c, [catalog]);
    expect(c.features.filter(f => /^Elemental (Incarnation|Aura|Dominion):/.test(f.name))).toHaveLength(12);
    expect(c.features.some(f => f.name === 'Fire')).toBe(false);
    expect(c.usage['feat:Elemental Aura'].used).toBe(1);
  });
  it('keeps the archived Unyielding Beastform feature data', () => {
    const unyielding = catalog.entries.flatMap(e => e.features ?? []).flatMap(f => f.automation?.beastforms ?? [])
      .find(f => f.name === 'Epic Aquatic Beast')!.features!.find(f => f.name === 'Unyielding')!;
    expect(unyielding.automation?.mitigation?.[0]).toMatchObject({ passive: true, saveArmor: 1 });
  });
});
