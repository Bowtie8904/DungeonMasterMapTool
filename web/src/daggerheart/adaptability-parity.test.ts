// Adaptability (Human) and the other `when: "failure"` roll triggers, the converted v2 rule on the real sheet and chat card (the v1
// half was retired in task M2; v1's repeat is kept as a literal):
// offered only on a roll that may have failed (no critical, no known success), Adaptability only on a roll that used one of the
// character's own Experiences (the roll dialog's `experience` tag), and the repeat posted from a host-shaped roll message (whose
// breakdown names absent part sources null) carries no null source the host would refuse. The host side is in OnlineSessionServerTest
// (v2AdaptabilityRerollsARealPostedRollThatUsedAnExperience).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import type { Automation as V2Automation, Category } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import { EXPERIENCE_ROLL_TAG } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import type { Automation } from '../automation-v2/v1-types';

type Entry = { id: string; name: string; automation?: Automation; features?: { name: string; automation?: Automation }[] };
function entry(file: string, id: string): Entry {
  const found = (JSON.parse(v1CatalogText(file)).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}

const convert = (automation: Automation, category: Category): Automation =>
  convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'x', name: 'X', automation }] })
    .entries[0].automation as V2Automation as unknown as Automation;

const AXE: Weapon = { name: 'Axe of Fortunis', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d10+2', hands: 2, tier: 3 };

interface Case { id: string; category: Category; automation: () => Automation; place: (c: CharacterSheet, automation: Automation) => void }
const ADAPTABILITY: Case = { id: 'human', category: 'ancestries',
  automation: () => entry('ancestries.json', 'human').features!.find(feature => feature.name === 'Adaptability')!.automation!,
  place: (c, automation) => { c.heritage = [{ source: 'Ancestry - Human', name: 'Adaptability', text: '', automation }]; } };
const LUCKY: Case = { id: 'axe-of-fortunis', category: 'weapons', automation: () => entry('weapons.json', 'axe-of-fortunis').automation!,
  place: (c, automation) => { c.activeWeapons.push({ ...AXE, automation }); } };

let nextId = 1;
/** A roll message as the host posts it: every breakdown part without a source names it null. */
function message(extra: Partial<RollMessage> & { faces?: [number, number] } = {}): RollMessage {
  const id = nextId++;
  const [hope, fear] = extra.faces ?? [3, 5];
  const none = null as unknown as undefined;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Instinct', expression: '2d12+3+2',
    rolls: [hope, fear], total: hope + fear + 5, source: `action,trait:Instinct,${EXPERIENCE_ROLL_TAG}`, actorId: 'hero',
    rollSource: { name: 'Nature’s Tongue', text: '', source: 'Sage' },
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [hope], total: hope, rollSource: none },
      { label: 'Fear die', expression: '1d12', rolls: [fear], total: fear, rollSource: none },
      { label: 'Instinct trait', expression: '3', rolls: [], total: 3, rollSource: none },
      { label: 'Experience - Trail', expression: '2', rolls: [], total: 2, rollSource: none }], ...extra };
}
const attack = (extra: Partial<RollMessage> & { faces?: [number, number] } = {}) =>
  message({ label: 'Attack', source: 'attack,action,trait:Strength', weapon: AXE.name, ...extra });

afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); });

function sheetWith(test: Case): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 5; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  test.place(c, convert(test.automation(), test.category));
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const shapeOf = (request: RollRequest) => ({ label: request.label, expression: request.expression, source: request.source,
  rollSource: request.rollSource, contributions: request.contributions?.map(part => [part.label, part.expression]) });

/** The repeat v1 posted (retired in task M2): the original roll's expression, source and parts, relabelled and tagged `reroll`. */
const repeat = (label: string, source: string) => ({ label, expression: '2d12+3+2', source,
  rollSource: { name: 'Nature’s Tongue', text: '', source: 'Sage' },
  contributions: [['Hope die', '1d12'], ['Fear die', '1d12'], ['Instinct trait', '3'], ['Experience - Trail', '2']] });

async function v2Reroll(test: Case, m: RollMessage) {
  installFakeDom();
  const c = sheetWith(test);
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  renderSheetView({ character: c, bus, onRoll: roll => { rolls.push(roll); return true; }, onV2Commit: commit });
  await settle();
  const [action] = await bus.v2RollActions!(m);
  if (!action) return undefined;
  await (action.element as unknown as FakeElement).buttons()[0].click();
  await settle();
  expect(commit).toHaveBeenCalledOnce();
  const [request] = rolls;
  // The host refuses a part whose source is anything but a description (OnlineSessionServer.rollSource).
  expect(JSON.stringify(request)).not.toContain('null');
  return shapeOf(request);
}

describe('Adaptability on the real sheet and chat card', () => {
  it('offers the reroll on a possibly failed roll that used an Experience and posts the same repeat', async () => {
    for (const m of [message(), message({ faces: [9, 2] }), message({ difficulty: 20 })]) {
      expect(await v2Reroll(ADAPTABILITY, m)).toEqual(repeat('Instinct - Adaptability: reroll', `action,trait:Instinct,${EXPERIENCE_ROLL_TAG},reroll`));
    }
  });

  it.each([
    ['without an Experience', () => message({ source: 'action,trait:Instinct' })],
    ['on a critical', () => message({ faces: [6, 6] })],
    ['on a known success', () => message({ difficulty: 10 })],
    ['on a damage roll', () => message({ kind: undefined, source: `damage,${EXPERIENCE_ROLL_TAG}` })],
  ])('hides the reroll %s', async (_name, roll) => {
    const m = roll();
    expect(await v2Reroll(ADAPTABILITY, m)).toBeUndefined();
  });
});

describe('the other "failure" rerolls hide on a roll known to succeed', () => {
  it('Lucky (Axe of Fortunis) rerolls a failed attack only', async () => {
    const failed = attack();
    expect(await v2Reroll(LUCKY, failed)).toEqual(repeat('Attack - Lucky: reroll the failed attack', 'attack,action,trait:Strength,reroll'));
    for (const m of [attack({ faces: [6, 6] }), attack({ difficulty: 5 })]) {
      expect(await v2Reroll(LUCKY, m)).toBeUndefined();
    }
  });
});

describe('the roll dialog tags a roll that used an Experience', () => {
  async function roll(experience: boolean) {
    const { body } = installFakeDom();
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hope.on = 3; c.hope.slots = 6;
    c.experiences = [{ name: 'Trail', mod: 2 }];
    c.activeWeapons.push({ ...AXE });
    const rolls: RollRequest[] = [];
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; } }) as unknown as FakeElement;
    await settle();
    await root.buttons('Equipment')[0].click();
    await settle();
    await root.buttons().find(button => button.text().startsWith('Attack '))!.click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    if (experience) {
      const select = dialog.querySelectorAll('select').find(candidate => candidate.querySelectorAll('option').some(option => option.text().startsWith('Trail')))!;
      select.value = '0';
      await select.dispatch('change');
    }
    vi.spyOn(Math, 'random').mockReturnValue(0);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    return rolls[0].source!.split(',');
  }

  it.each([true, false])('with an Experience: %s', async experience => {
    expect((await roll(experience)).includes(EXPERIENCE_ROLL_TAG)).toBe(experience);
  });
});
