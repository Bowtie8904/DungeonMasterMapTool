import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, type DomainCard } from './data';

// The v1 runtime checks of these cards (v1 roll options and triggers, runAction, v1 effect mitigation) were retired (task M2).

const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
function caster(id: string) {
  const c = emptyCharacter('Caster');
  c.hp = { on: 0, slots: 6, total: 6 };
  c.stress = { on: 0, slots: 6, total: 6 };
  c.hope.on = 6;
  c.traits.find(trait => trait.name === 'Knowledge')!.spellcast = true;
  const entry = catalog.entries.find(card => card.id === id)!;
  const card: DomainCard = { name: entry.name, domain: 'Blood', level: entry.level!, type: 'Spell',
    recall: entry.recall!, text: entry.text!, automation: entry.automation };
  c.loadout.push(card);
  return { c, a: card.automation!, key: `card:${card.name}` };
}

describe('Blood domain feedback', () => {
  it('creates Lifeblood through a host-owned enchanted-item action, not an unlinked buff', () => {
    const { a } = caster('lifeblood-talisman');
    expect(a.actions?.[0]).toMatchObject({ witchAction: 'lifeblood', bloodAutomation: true, cost: { hp: 1 } });
  });

  it('combines Bloodbath payment and Spellcast and configures a paid ally recovery', () => {
    const { a } = caster('bloodbath');
    expect(a.actions).toHaveLength(1);
    expect(a.actions![0]).toMatchObject({ hostRollAction: true, actionRoll: { trait: 'spellcast' }, cost: { hope: 1 },
      chatBenefits: [{ cost: { stress: 1 }, steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] });
  });
});
