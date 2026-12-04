// Task F4 test support: builds src/test/resources/daggerheart/automation-v2/generated-weapon-host.json from the real catalog
// entries through the v1 converter, so the host tests (GeneratedWeaponHostTest, OnlineSessionServerTest) read converter output.
// f4-parity.test.ts rebuilds it and requires the file to match; regenerate it with
// `WRITE_F4_FIXTURE=1 npx vite-node src/daggerheart/f4-host-fixture.ts` in `web` after a converter change.
import { writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { v1CatalogText } from '../catalog-fixtures';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import { derivedStats, syncDerived } from './engine';
import type { Automation } from '../automation-v2/v1-types';

export const F4_HOST_FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/generated-weapon-host.json', import.meta.url));

type Entry = { id: string; features: Array<{ name: string; text: string; automation: Automation }> };
// The v1 originals (R3 rewrote the converting entries of classes.json as v2).
const classes = (): Entry[] => (JSON.parse(v1CatalogText('classes')) as { entries: Entry[] }).entries;

/** The converted automation of a real catalog feature. */
export function convertedFeature(entry: string, name: string): { name: string; text: string; automation: Automation } {
  const feature = structuredClone(classes().find(item => item.id === entry)!.features.find(item => item.name === name)!);
  // Task TX3a: its texts named as the class feature row (source "Class") the tests and the host fixture hold it on shows them.
  return { ...feature, automation: convertV1Automation(feature.automation, 'classes', '/automation', new Map(), feature.name, feature.name,
    { source: feature.name, origin: 'Class' }) as unknown as Automation };
}

/** A differently named generated weapon whose own modifiers include Proficiency, which the host folds (reuse of the primitive). */
const tailSwipe = { rules: [{ id: 'weapon', trigger: { type: 'passive' }, steps: [
  { type: 'generatedWeapon', name: 'Tail Swipe', slot: 'Primary', range: 'Very Close', damage: 'd10+d4', damageType: 'phys', hands: 1, tier: 1,
    trait: 'Agility', steps: [{ type: 'modify', stat: 'proficiency', value: 1 }, { type: 'modify', stat: 'evasion', value: 1 }] }] }] } as unknown as Automation;

const dagger: Weapon = { name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+1', hands: 1, tier: 1 };

function sheet(feature: { name: string; text: string; automation: Automation }, real: boolean): CharacterSheet {
  const c = emptyCharacter('Tail');
  c.mancer = { done: true };
  c.features = [{ source: 'Class', name: feature.name, text: feature.text, automation: structuredClone(feature.automation) }];
  if (real) c.activeWeapons = [structuredClone(dagger)];
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

export function f4HostFixture() {
  const features = [convertedFeature('brawler', 'I Am The Weapon'), { name: 'Swipe', text: '', automation: tailSwipe }];
  const cases = features.flatMap(feature => [false, true].map(real => {
    const c = sheet(feature, real);
    return { name: `${feature.name}: ${real ? 'a real weapon is active' : 'the generated weapon is active'}`, sheet: JSON.parse(JSON.stringify(c)),
      proficiency: derivedStats(c).proficiency, evasion: derivedStats(c).evasion };
  }));
  return { description: 'Task F4, written by web/src/daggerheart/f4-host-fixture.ts from the converted catalog entries: a v2 generatedWeapon step\'s own '
    + 'modifiers count only while the generated weapon is the only active weapon (browser derived values per case), and the converted Pummeljoy '
    + 'automation for the host reward and critical Proficiency tests. Asserted by f4-parity.test.ts, GeneratedWeaponHostTest and OnlineSessionServerTest.',
  cases, pummeljoy: convertedFeature('brawler-juggernaut-mastery', 'Pummeljoy').automation };
}

export const f4HostFixtureText = (): string => `${JSON.stringify(f4HostFixture(), null, 2)}\n`;

// Written only when asked (WRITE_F4_FIXTURE=1), never when a test imports this module.
if (process.env.WRITE_F4_FIXTURE === '1') writeFileSync(F4_HOST_FIXTURE, f4HostFixtureText());
