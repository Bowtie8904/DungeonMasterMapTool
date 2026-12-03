// Task F4: v1/v2 parity of Automation.unarmedWeapon (the generic generatedWeapon step) and Automation.criticalMelee (a roll
// reward bonus rule plus critical-only outgoingDamage Proficiency), from the real catalog entries. The v1 path is the legacy
// branch of generated-weapon.ts and brawler.ts's criticalMeleeBonus; the v2 path is the converted source read by the same
// generic sheet code. Host parity: GeneratedWeaponHostTest and OnlineSessionServerTest (convertedCriticalMelee...).
import { readFileSync } from 'node:fs';
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { criticalMeleeBonus } from './brawler';
import { emptyCharacter, type CharacterSheet, type TraitName, type Weapon } from './data';
import { derivedStats, statBreakdown, syncDerived, type Automation } from './engine';
import type { RollMessage } from '../protocol';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { F4_HOST_FIXTURE, f4HostFixtureText } from './f4-host-fixture';

type Entry = { id: string; features: Array<{ name: string; text: string; automation: Automation }> };
const classes = (JSON.parse(v1CatalogText('classes.json')) as
  { entries: Entry[] }).entries;
const catalogFeature = (entry: string, name: string) =>
  structuredClone(classes.find(item => item.id === entry)!.features.find(feature => feature.name === name)!);
const v2 = (auto: Automation): Automation => convertV1Automation(structuredClone(auto), 'classes', '/automation') as unknown as Automation;
const hostFixture = JSON.parse(readFileSync(F4_HOST_FIXTURE, 'utf8')) as { cases: Array<{ name: string; sheet: CharacterSheet; proficiency: number; evasion: number }> };

function brawler(version: 1 | 2, setup: (c: CharacterSheet) => void = () => undefined): CharacterSheet {
  const c = emptyCharacter('Kai');
  c.mancer = { done: true };
  c.evasion = 10;
  const feature = catalogFeature('brawler', 'I Am The Weapon');
  c.features = [{ source: 'Class', name: feature.name, text: feature.text, automation: version === 1 ? feature.automation : v2(feature.automation) }];
  c.traits.find(t => t.name === 'Instinct')!.mod = 2;
  c.traits.find(t => t.name === 'Presence')!.mod = 2;
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const row = (w: Weapon) => { const { instanceId: _id, ...rest } = w; return rest; };
const dagger: Weapon = { name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+1', hands: 1, tier: 1 };

describe('F4 unarmedWeapon parity (I Am The Weapon)', () => {
  it('converts to a generatedWeapon step that names only data', () => {
    const json = JSON.stringify(v2(catalogFeature('brawler', 'I Am The Weapon').automation));
    expect(json).toContain('"type":"generatedWeapon"');
    expect(json).not.toMatch(/Brawler unarmed|I Am The Weapon/);
  });

  it('grants the same active weapon, highest trait and +1 Evasion while no other weapon is active', () => {
    const c1 = brawler(1);
    const c2 = brawler(2);
    expect(c2.activeWeapons.map(row)).toEqual(c1.activeWeapons.map(row));
    expect(c1.activeWeapons[0]).toMatchObject({ name: "Brawler's Strike", trait: 'Instinct', damage: 'd8+d6', range: 'Melee', generated: 'brawler' });
    expect(derivedStats(c2).evasion).toBe(derivedStats(c1).evasion);
    expect(derivedStats(c2).evasion).toBe(11);
    // v1 grants the bonus as an effect named after the feature; v2 as the feature's own modifier with the same label, shown as a
    // display-only buff with v1's name, kind and text (it carries no modifiers, so the bonus counts once).
    const buff = (c: CharacterSheet) => c.effects.map(({ name, kind, text, until }) => ({ name, kind, text, until }));
    expect(c1.effects.map(e => e.name)).toEqual(['I Am The Weapon']);
    expect(buff(c2)).toEqual(buff(c1));
    expect(c2.effects[0].modifiers).toBeUndefined();
    const label = (c: CharacterSheet) => statBreakdown(c).evasion.filter(part => part.value === 1).map(part => part.label);
    expect(label(c2)).toEqual(label(c1));
  });

  it('removes the weapon and its Evasion once another weapon is equipped, in both versions', () => {
    for (const version of [1, 2] as const) {
      const c = brawler(version);
      c.activeWeapons.push(structuredClone(dagger));
      syncDerived(c);
      expect(c.activeWeapons.map(w => w.name), `v${version}`).toEqual(['Dagger']);
      expect(derivedStats(c).evasion, `v${version}`).toBe(10);
      expect(c.effects, `v${version}`).toEqual([]);
    }
  });

  it('keeps a saved trait choice: v1 brawlerTrait seeds the v2 trait state', () => {
    const c1 = brawler(1, c => { c.brawlerTrait = 'Strength'; });
    const c2 = brawler(2, c => { c.brawlerTrait = 'Strength'; });
    expect(c1.activeWeapons[0].trait).toBe('Strength');
    expect(c2.activeWeapons[0].trait).toBe('Strength');
    const key = c2.features[0].instanceId!;
    expect(c2.automationState!.sources[key].state).toEqual({ unarmedTrait: 'Strength' });
  });

  it('keeps its first default trait while the player has not chosen, as v1 does', () => {
    for (const version of [1, 2] as const) {
      const c = brawler(version);
      expect(c.activeWeapons[0].trait).toBe('Instinct');
      c.traits.find(t => t.name === 'Agility')!.mod = 4;
      syncDerived(c);
      expect(c.activeWeapons[0].trait, `v${version}`).toBe('Instinct');
    }
  });

  it('commits the weapon row\'s trait choice as the v2 source state, where v1 writes the sheet field', async () => {
    installFakeDom();
    const commits: V2CommitRequest[] = [];
    const c2 = brawler(2);
    const root = renderSheetView({ character: c2, bus: new SheetBus(), onRoll: () => true, onLog: () => {},
      onV2Commit: async request => { commits.push(request); return true; } }) as unknown as FakeElement;
    await settle();
    await root.buttons('Equipment')[0].click();
    const select = root.querySelectorAll('select').find(item => item.ariaLabel === "Brawler's Strike trait")!;
    expect(select.value).toBe('Instinct');
    select.value = 'Presence';
    await select.dispatch('change');
    await settle();
    expect(commits).toHaveLength(1);
    expect(commits[0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'setState', state: 'unarmedTrait', value: 'Presence' }));
    expect(commits[0].reports).toEqual([]);

    const c1 = brawler(1);
    const root1 = renderSheetView({ character: c1, bus: new SheetBus(), onRoll: () => true, onLog: () => {} }) as unknown as FakeElement;
    await settle();
    await root1.buttons('Equipment')[0].click();
    const select1 = root1.querySelectorAll('select').find(item => item.ariaLabel === "Brawler's Strike trait")!;
    select1.value = 'Presence';
    await select1.dispatch('change');
    expect(c1.brawlerTrait).toBe('Presence' as TraitName);
    // The committed v2 state gives the same weapon trait as the v1 field.
    const key = c2.features[0].instanceId!;
    c2.automationState = { version: 1, sources: { [key]: { source: { kind: 'feature', name: 'I Am The Weapon' }, state: { unarmedTrait: 'Presence' } } } };
    syncDerived(c2);
    syncDerived(c1);
    expect(c2.activeWeapons[0].trait).toBe(c1.activeWeapons[0].trait);
  });

  it('attacks with the generated weapon\'s trait and damage in both versions', async () => {
    const attack = async (c: CharacterSheet) => {
      installFakeDom();
      const rolls: RollRequest[] = [];
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; }, onLog: () => {} }) as unknown as FakeElement;
      await settle();
      await root.buttons('Equipment')[0].click();
      const button = root.querySelectorAll('button').find(item => item.text().startsWith('Attack'))!;
      return button.text();
    };
    expect(await attack(brawler(2))).toBe(await attack(brawler(1)));
  });

  it('keeps the shared host fixture equal to the converter output of the real catalog entries', () => {
    // A converter change must regenerate the fixture the host tests read (see f4-host-fixture.ts).
    expect(readFileSync(F4_HOST_FIXTURE, 'utf8').replace(/\r\n/g, '\n')).toBe(f4HostFixtureText());
  });

  it('applies a generated weapon\'s own modifiers only while it is the only weapon, also when reused under another name (shared host fixture)', () => {
    expect(hostFixture.cases.map(item => item.name)).toEqual(['I Am The Weapon: the generated weapon is active',
      'I Am The Weapon: a real weapon is active', 'Swipe: the generated weapon is active', 'Swipe: a real weapon is active']);
    for (const item of hostFixture.cases) {
      const c = structuredClone(item.sheet);
      expect(derivedStats(c).proficiency, item.name).toBe(item.proficiency);
      expect(derivedStats(c).evasion, item.name).toBe(item.evasion);
    }
  });
});

describe('F4 criticalMelee parity (Pummeljoy)', () => {
  const pummeljoy = () => catalogFeature('brawler-juggernaut-mastery', 'Pummeljoy');
  function sheet(version: 1 | 2, weapon: Weapon): CharacterSheet {
    const c = emptyCharacter('Kai');
    c.mancer = { done: true };
    const feature = pummeljoy();
    c.features = [{ source: 'Subclass', name: feature.name, text: feature.text, automation: version === 1 ? feature.automation : v2(feature.automation) }];
    c.activeWeapons = [structuredClone(weapon)];
    c.stress.on = 3;
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }
  const fists: Weapon = { name: 'Fists', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: 'd8', hands: 1, tier: 1 };
  const bow: Weapon = { name: 'Bow', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Far', damage: 'd6', hands: 2, tier: 1 };
  let id = 5000;
  const attack = (weapon: Weapon, hope: number, fear: number): RollMessage => {
    const n = id++;
    return { id: n, ts: n * 10, fromId: 'me', from: 'Kai', kind: 'duality', label: `Attack - ${weapon.name}`, expression: '1d12+1d12',
      rolls: [hope, fear], total: hope + fear, source: `attack,trait:${weapon.trait},action`, weapon: weapon.name, rewardClaimed: false,
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [hope], total: hope }, { label: 'Fear die', expression: '1d12', rolls: [fear], total: fear }] };
  };

  it.each([
    ['a critical Melee attack', fists, 7, 7],
    ['a Melee attack with Hope', fists, 9, 3],
    ['a critical ranged attack', bow, 6, 6],
  ])('adds the same Hope and Stress to the one reward claim on %s', (_name, weapon, hope, fear) => {
    const m = attack(weapon, hope, fear);
    const v1 = criticalMeleeBonus(sheet(1, weapon), weapon.name, hope === fear);
    installFakeDom();
    const bus = new SheetBus();
    renderSheetView({ character: sheet(2, weapon), bus, onRoll: () => true, onLog: () => {} });
    const bonus = bus.v2RollReward!(m);
    expect({ hope: bonus.hope, stress: bonus.stress }).toEqual({ hope: v1.hope, stress: v1.stress });
    expect(bonus.rules.map(rule => rule.rule)).toEqual(v1.hope ? ['critical-melee-reward'] : []);
  });

  async function damage(version: 1 | 2, weapon: Weapon, critical: boolean) {
    installFakeDom();
    const rolls: RollRequest[] = [];
    const bus = new SheetBus();
    renderSheetView({ character: sheet(version, weapon), bus, onRoll: request => { rolls.push(request); return true; }, onLog: () => {} });
    await settle();
    bus.damage!(weapon.name, critical);
    await settle();
    const { body } = { body: (globalThis as unknown as { document: { body: FakeElement } }).document.body };
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    return { expression: rolls[0]?.expression, label: rolls[0]?.contributions?.[0]?.label };
  }

  it.each([
    ['a critical Melee hit', fists, true],
    ['an ordinary Melee hit', fists, false],
    ['a critical ranged hit', bow, true],
  ])('gives the same damage Proficiency on %s', async (_name, weapon, critical) => {
    const v1 = await damage(1, weapon, critical);
    expect(await damage(2, weapon, critical)).toEqual(v1);
    expect(v1.label).toContain(`Proficiency ${critical && weapon === fists ? 2 : 1}`);
  });
});
