// D2-c1: entry-level v1/v2 parity of the maintained catalog entries whose last open field this task converted.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollTriggerViews, type V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { Category } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import { availableRollTriggers, type Automation } from './engine';
import { postedRoll } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;
type CatalogEntry = { id: string; name: string; features?: { automation?: Automation }[]; automation?: Automation;
  weapon?: { slot: string; trait: string; range: string; damage: { dice: string; bonus: number; type: string } } };

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 };

function converted(automation: Automation, category: Category): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

function catalogEntry(file: string, id: string): CatalogEntry {
  const path = fileURLToPath(new URL(`../../../dmmap-daggerheart/${file}`, import.meta.url));
  const entry = (JSON.parse(readFileSync(path, 'utf8')).entries as CatalogEntry[]).find(item => item.id === id);
  if (!entry) throw new Error(`Missing ${id} in ${file}`);
  return entry;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; },
    onV2Commit: commit, supportsRollMultipliers: () => true }) as unknown as FakeElement;
  return { root, rolls, commit, bus };
}

type Host = 'feature' | 'card' | 'item' | 'weapon' | 'attach';
const COMPLETED: Array<{ file: string; id: string; host: Host; roll: 'attack' | 'damage'; setup?: (c: Sheet) => void }> = [
  { file: 'classes.json', id: 'assassin-executioners-guild-foundation', host: 'feature', roll: 'damage' },
  { file: 'classes.json', id: 'guardian-vengeance-specialization', host: 'feature', roll: 'damage' },
  { file: 'domain-cards.json', id: 'invoke-torment', host: 'card', roll: 'damage' },
  { file: 'domain-cards.json', id: 'voice-of-reason', host: 'card', roll: 'damage', setup: c => { c.stress.on = c.stress.slots; } },
  { file: 'items.json', id: 'titans-girdle', host: 'item', roll: 'damage' },
  { file: 'items.json', id: 'tarrasque-sinew', host: 'attach', roll: 'damage' },
  { file: 'items.json', id: 'tortoise-horn', host: 'attach', roll: 'damage' },
  ...['hatchet', 'improved-hatchet', 'advanced-hatchet', 'legendary-hatchet'].map(id =>
    ({ file: 'weapons.json', id, host: 'weapon' as const, roll: 'damage' as const })),
  { file: 'weapons.json', id: 'blitz-hammer', host: 'weapon', roll: 'attack' },
  { file: 'weapons.json', id: 'powered-gauntlet', host: 'weapon', roll: 'attack' },
  { file: 'weapons.json', id: 'hammer-of-wrath', host: 'weapon', roll: 'attack' },
  { file: 'weapons.json', id: 'bec-de-corbin', host: 'weapon', roll: 'attack' },
];

function baseCharacter(): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  return c;
}

function hostedCharacter(entry: CatalogEntry, host: Host, version: 1 | 2): Sheet {
  const raw = host === 'feature' ? entry.features!.find(feature => feature.automation)!.automation!
    : host === 'attach' ? (entry.automation as unknown as { attach: { automation: Automation } }).attach.automation : entry.automation!;
  const category: Category = host === 'feature' ? 'classes' : host === 'card' ? 'domain-cards' : host === 'weapon' ? 'weapons' : 'items';
  const automation = version === 1 ? raw : converted(raw, category);
  const c = baseCharacter();
  const sword = { ...SWORD };
  if (host === 'feature') c.features = [{ source: 'Class', name: 'Host', text: '', automation }];
  else if (host === 'card') c.loadout = [{ name: 'Host', level: 1, domain: 'Splendor', type: 'Ability', recall: 0, text: '', automation }];
  else if (host === 'item') c.inventory = [{ name: 'Host', type: 'gear', qty: 1, automation }];
  if (host === 'attach') sword.automation = automation;
  if (host === 'weapon') {
    const stats = entry.weapon!;
    const weapon: Weapon = { name: entry.name, slot: stats.slot === 'secondary' ? 'Secondary' : 'Primary', damageType: 'phys',
      trait: stats.trait as Weapon['trait'], range: stats.range, damage: `${stats.damage.dice}${stats.damage.bonus ? `+${stats.damage.bonus}` : ''}`,
      hands: 1, tier: 1, automation };
    if (weapon.slot === 'Secondary') c.activeWeapons.push(sword);
    c.activeWeapons.push(weapon);
  } else c.activeWeapons.push(sword);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('D2-c1 maintained entries completed by the damage-option conversion', () => {
  it.each(COMPLETED.map(item => [item.id, item] as const))('plays %s identically in v1 and v2', async (_id, spec) => {
    const entry = catalogEntry(spec.file, spec.id);
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = hostedCharacter(entry, spec.host, version);
      spec.setup?.(c);
      const before = [c.hope.on, c.stress.on];
      const ui = render(c);
      await settle();
      const primary = c.activeWeapons.find(weapon => weapon.slot === 'Primary')!;
      if (spec.roll === 'damage') expect(ui.bus.damage?.(primary.name)).toBe(true);
      else {
        await ui.root.buttons('Equipment')[0].click();
        await settle();
        await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
      }
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) {
        const box = row.querySelector('input[type="checkbox"]')!;
        if (!box.checked && !box.disabled) await box.toggle(true);
      }
      await settle();
      const rows = dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text());
      const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+|Modifier/.test(text));
      const send = dialog.buttons('Roll to chat')[0];
      const blocked = send.disabled ? dialog.querySelector('div.error')?.text() : undefined;
      if (!blocked) { await send.click(); await settle(); }
      const [request] = ui.rolls;
      let net = [c.hope.on - before[0], c.stress.on - before[1]];
      if (version === 2) {
        net = [0, 0];
        for (const run of ui.commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations) {
          const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track ?? (op.resource as { track?: string } | undefined)?.track;
          if (op.type === 'spend' && typeof op.amount === 'number' && (track === 'hope' || track === 'stress'))
            net[track === 'hope' ? 0 : 1] += track === 'hope' ? -op.amount : op.amount;
        }
      }
      transcripts.push({ rows, preview, blocked, sent: ui.rolls.length, net,
        request: request && { label: request.label, source: request.source, expression: request.expression,
          contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) } });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { rows: string[] }).rows.length).toBeGreaterThan(0);
  });

  it('shows the real Jump Scare trigger on magic damage only, with its Stress cost', async () => {
    const entry = catalogEntry('domain-cards.json', 'jump-scare');
    const seen: number[] = [];
    for (const weapon of [SWORD, { ...SWORD, name: 'Staff', damageType: 'magic' as const, trait: 'Instinct' as const }]) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        installFakeDom();
        const c = baseCharacter();
        c.activeWeapons.push({ ...weapon });
        const automation = version === 1 ? entry.automation! : converted(entry.automation!, 'domain-cards');
        c.loadout = [{ name: 'Jump Scare', level: 6, domain: 'Dread', type: 'Ability', recall: 1, text: '', automation }];
        expect(syncAutomationState(c)).toBeUndefined();
        const source = weapon.damageType === 'magic' ? 'damage,magicdamage' : 'damage';
        const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'damage', label: `${weapon.name} damage`,
          expression: '1d8', rolls: [5], total: 5, source, weapon: weapon.name, ref: 'r1' };
        if (version === 1) transcripts.push(availableRollTriggers(c, { source, hope: 0, fear: 0, total: 5, kind: 'damage', weapon: weapon.name })
          .map(item => [item.trigger.id, item.trigger.label, item.trigger.cost]));
        else {
          const posted = postedRoll(c, message)!;
          const views = await rollTriggerViews(sheetContext(c), sheetSources(c).sources, posted.roll, posted.meta, () => ({ actor: c.name }));
          transcripts.push(views.map(view => [view.rule.id.replace(/^trigger-/, ''), view.rule.label,
            Object.fromEntries(view.cost.map(part => [(part.pool as { track: string }).track, part.amount]))]));
        }
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
      seen.push((transcripts[0] as unknown[]).length);
    }
    expect(seen).toEqual([0, 1]);
  });
});
