// D2-c1: v1/v2 parity of `ActionDef.sendRoll` on the real sheet, including the maintained entries it completes.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { v1CatalogText } from '../catalog-fixtures';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog, convertV1Effect, SEND_ROLL_PREEMPTED_BY } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;

function converted(automation: Automation, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

function character(automation: Automation, version: 1 | 2): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 5;
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 3;
  c.traits.find(trait => trait.name === 'Agility')!.mod = 2;
  c.traits.find(trait => trait.name === 'Instinct')!.mod = 3;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation: version === 1 ? automation : converted(automation) }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: Sheet, send = true) {
  const rolls: RollRequest[] = [];
  const logs: Array<[string, unknown]> = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return send; },
    onLog: (text, source) => logs.push([text, source]), onV2Commit: commit }) as unknown as FakeElement;
  return { root, rolls, logs, commit };
}

function netChange(c: Sheet, before: number[], commit: ReturnType<typeof render>['commit'], version: 1 | 2): number[] {
  if (version === 1) return [c.hope.on - before[0], c.stress.on - before[1], c.armorTrack.on - before[2]];
  const net = [0, 0, 0];
  for (const run of commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations) {
    const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track ?? (op.resource as { track?: string } | undefined)?.track;
    const index = ['hope', 'stress', 'armor'].indexOf(track ?? '');
    if (index >= 0 && op.type === 'spend' && typeof op.amount === 'number') net[index] += index === 0 ? -op.amount : op.amount;
  }
  return net;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const action = (sendRoll: Record<string, unknown>, extra: Record<string, unknown> = {}) =>
  ({ actions: [{ id: 'roll', label: 'Roll It', sendRoll, ...extra }] }) as unknown as Automation;

describe('D2-c1 sendRoll sheet parity', () => {
  it.each([
    ['plain die', { dice: '1d6', label: 'Plain' }, {}],
    ['die against Evasion', { dice: '1d4', base: 'evasion', label: 'Defend: Evasion against this attack' }, { cost: { stress: 1 } }],
    ['tier count without a die', { dice: '@tier', base: 'evasion', label: 'Keen Defenses' }, {}],
    ['tier dice', { dice: '@tierd20', label: 'Rampage' }, {}],
    ['Proficiency dice', { dice: '@total_proficiencyd6', label: 'Parry' }, { cost: { hope: 1 } }],
    ['Proficiency dice, keep one', { dice: '@total_proficiencyd4kh1', label: 'Troublemaker' }, {}],
    ['trait dice, keep one', { dice: '@Agilityd6kh1', base: 'evasion', label: 'Darksmoke' }, {}],
    ['Armor slots left', { dice: '@armor_available', base: 'evasion', label: 'Deflecting' }, { cost: { armor: 1 } }],
    ['Armor Score', { dice: '@armor_score', base: 'evasion', label: 'Deflecting' }, {}],
    ['a count of zero', { dice: '@Strengthd6', label: 'Nothing' }, {}],
    ['a long label', { dice: '1d4', label: 'L'.repeat(100) }, {}],
  ] as const)('sends the same chat roll and report for %s', async (_name, sendRoll, extra) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(action({ ...sendRoll }, { ...extra }), version);
      c.activeArmor = { name: 'Armor', score: 3, tier: 1, major: 2, severe: 5 };
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      const button = ui.root.buttons('Roll It')[0] ?? ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!;
      const state = [button.text(), button.disabled, button.title];
      await button.click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      const [request] = ui.rolls;
      transcripts.push({ state, label: request.label, expression: request.expression, source: request.source, rollSource: request.rollSource,
        contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]),
        logs: ui.logs, net: netChange(c, before, ui.commit, version) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  it.each([
    { name: 'no Spellcast trait', spellcast: false },
    { name: 'a Spellcast trait', spellcast: true },
  ])('blocks and sends a Spellcast roll like v1 with $name', async ({ spellcast }) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(action({ dice: '@spellcastd6', label: 'Commune' }, { cost: { stress: 1 } }), version);
      c.traits.find(trait => trait.name === 'Instinct')!.spellcast = spellcast;
      c.traits.find(trait => trait.name === 'Instinct')!.mod = spellcast ? 2 : 0;
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      const button = ui.root.buttons('Roll It')[0] ?? ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!;
      const state = [button.text(), button.disabled, button.title];
      if (!button.disabled) { await button.click(); await settle(); }
      transcripts.push({ state, rolls: ui.rolls.map(request => [request.expression, request.contributions?.map(part => part.expression)]),
        logs: ui.logs, net: netChange(c, before, ui.commit, version) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { state: unknown[] }).state[1]).toBe(!spellcast);
  });

  it('pays nothing and reports the connection problem when the roll could not be sent (v1)', async () => {
    installFakeDom();
    const c = character(action({ dice: '1d4', base: 'evasion', label: 'Defend' }, { cost: { stress: 1 } }), 1);
    const before = [c.hope.on, c.stress.on, c.armorTrack.on];
    const ui = render(c, false);
    await settle();
    await (ui.root.buttons('Roll It')[0] ?? ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!).click();
    await settle();
    expect(netChange(c, before, ui.commit, 1)).toEqual([0, 0, 0]);
    expect(ui.logs[0][0]).toContain('The roll was not sent and nothing was spent');
  });

  it('posts the roll before committing its cost, as v1 (F1b): a rejected commit leaves the roll in chat, unpaid', async () => {
    installFakeDom();
    const c = character(action({ dice: '1d4', base: 'evasion', label: 'Defend' }, { cost: { stress: 1 } }), 2);
    const order: string[] = [];
    const ui = render(c);
    ui.commit.mockImplementationOnce(async request => { order.push(`commit after ${ui.rolls.length} roll(s), sent ${request.rollSent}`); return false; });
    await settle();
    await ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!.click();
    await settle();
    expect(order).toEqual(['commit after 1 roll(s), sent true']);
    expect(ui.rolls).toHaveLength(1);
    expect(ui.logs).toEqual([]);
  });

  it('commits nothing when the post fails, and pays once for the roll a later use sends', async () => {
    installFakeDom();
    const c = character(action({ dice: '1d4', base: 'evasion', label: 'Defend' }, { cost: { stress: 1 } }), 2);
    const before = [c.hope.on, c.stress.on, c.armorTrack.on];
    let online = false;
    const rolls: RollRequest[] = [];
    const logs: string[] = [];
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { if (online) rolls.push(request); return online; },
      onLog: text => logs.push(text), onV2Commit: commit }) as unknown as FakeElement;
    await settle();
    await root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!.click();
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(logs[0]).toContain('nothing was spent');
    online = true;
    await root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!.click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    expect(netChange(c, before, commit as never, 2)).toEqual([0, 1, 0]);
  });

  it('refuses to roll while a Risk It All recovery is pending, like v1', async () => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(action({ dice: '1d4', label: 'Defend' }, { cost: { stress: 1 } }), version);
      c.pendingDeathRoll = { id: 'x' } as never;
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      const button = ui.root.buttons('Roll It')[0] ?? ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!;
      if (!button.disabled) { await button.click(); await settle(); }
      transcripts.push({ rolls: ui.rolls.length, logs: ui.logs.map(entry => entry[0]), net: netChange(c, before, ui.commit, version) });
    }
    expect((transcripts[1] as { rolls: number }).rolls).toBe(0);
    expect((transcripts[1] as { net: number[] }).net).toEqual([0, 0, 0]);
    expect((transcripts[1] as { logs: string[] }).logs[0]).toBe((transcripts[0] as { logs: string[] }).logs[0]);
  });

  it('keeps v1 semantics around amount and confirmation dialogs', async () => {
    const auto = action({ dice: '1d6', label: 'Confirmed' }, { confirm: 'Really?', cost: { hope: 1 } });
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      void (ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!).click();
      await settle();
      const dialog = openDialog(body)!;
      const confirmText = dialog.text();
      expect(ui.rolls).toHaveLength(0);
      await dialog.buttons('Continue')[0].click();
      await settle();
      transcripts.push({ confirmText, rolls: ui.rolls.map(request => request.expression), logs: ui.logs, net: netChange(c, before, ui.commit, version) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  it.each([
    [{ dice: '1d6', label: 'A' }, { actionRoll: { trait: 'Agility' } }, /sendRoll/],
    [{ dice: '@total_spellcastd6', label: 'A' }, {}, /dice/],
    [{ dice: '@armor_availabled6', label: 'A' }, {}, /dice/],
    [{ dice: '@Agility', label: 'A' }, {}, /dice/],
    [{ dice: '2d6+1', label: 'A' }, {}, /dice/],
    [{ dice: '1d6', base: 'armor', label: 'A' }, {}, /base/],
    [{ dice: '1d6', label: 'A', extra: true }, {}, /extra/],
  ])('rejects the forms v1 handled differently: %j %j', (sendRoll, extra, pattern) => {
    expect(() => converted(action({ ...sendRoll }, { ...extra }))).toThrow(pattern);
  });

  it('converts a trigger sendRoll as the roll the host made in v1 (G2c; a roll option sendRoll is a no-op, see d2a-disabled-rows)', () => {
    expect(() => converted({ rollTriggers: [{ id: 'a', label: 'A', on: 'action', sendRoll: { dice: '1d6', label: 'A' } }] } as unknown as Automation))
      .not.toThrow();
    expect(() => converted({ rollTriggers: [{ id: 'a', label: 'A', on: 'action', sendRoll: { dice: '@tier', label: 'A' } }] } as unknown as Automation))
      .toThrow(/sendRoll/);
    expect(() => converted({ rollOptions: [{ id: 'a', label: 'A', roll: 'action', sendRoll: { dice: '1d6', label: 'A' } }] } as unknown as Automation))
      .not.toThrow();
  });
});

describe('D2-c1 sendRoll commit batch, report and guard', () => {
  const allowed = new Set([...readFileSync(fileURLToPath(new URL('../../../src/main/java/dmmt/online/AutomationBatch.java', import.meta.url)), 'utf8')
    .match(/OPERATIONS = Set\.of\(([^;]*)\);/)![1].matchAll(/"(\w+)"/g)].map(match => match[1]));

  it('commits only operations the host batch accepts, and nothing for a cost-free roll', async () => {
    for (const cost of [{}, { hope: 1, stress: 1 }]) {
      installFakeDom();
      const c = character(action({ dice: '1d4', base: 'evasion', label: 'Defend' }, { cost }), 2);
      const ui = render(c);
      await settle();
      const button = ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!;
      await button.click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      const types = ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations).map(op => op.type);
      expect(types.every(type => allowed.has(type)), types.join()).toBe(true);
      expect(ui.commit.mock.calls.length).toBe(Object.keys(cost).length ? 1 : 0);
      expect(ui.logs.at(-1)![0]).toContain(Object.keys(cost).length ? 'spent' : 'used');
    }
  });

  it('merges multi-pool costs into one report line like v1', async () => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(action({ dice: '1d4', label: 'Defend' }, { cost: { hope: 1, stress: 1 } }), version);
      const ui = render(c);
      await settle();
      await ui.root.buttons().find(candidate => candidate.text().startsWith('Roll It'))!.click();
      await settle();
      transcripts.push(ui.logs);
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect(JSON.stringify(transcripts[0])).toMatch(/spent 1 Hope, 1 Stress|spent 1 Hope and 1 Stress|spent 1 Hope/);
  });

  it.each(SEND_ROLL_PREEMPTED_BY.filter(field => field !== 'hostOwned' && field !== 'helpAlly').map(field => [field] as const))('rejects sendRoll beside %s, which v1 handles first', field => {
    expect(() => converted(action({ dice: '1d6', label: 'A' }, { [field]: true }))).toThrow(/sendRoll/);
  });

  it('drops sendRoll beside helpAlly (K1): v1 opens Help an Ally instead and never sends it', () => {
    const rule = converted(action({ dice: '1d6', label: 'A' }, { helpAlly: { die: 8 } }));
    expect(JSON.stringify(rule)).not.toContain('requestChatRoll');
    expect(JSON.stringify(rule)).toContain('"type":"helpAlly"');
  });

  it('converts sendRoll beside hostOwned to the roll v1\'s host makes (G2c)', () => {
    expect(() => converted(action({ dice: '1d6', label: 'A' }, { hostOwned: true }))).not.toThrow();
  });
});

// ---- real entries -------------------------------------------------------------------------------------------------------------------

type CatalogEntry = { id: string; name: string; automation?: Automation; weapon?: { slot: string; trait: string; range: string; damage: { dice: string; bonus: number } };
  features?: { name: string; automation?: Automation }[] };

function catalogEntry(file: string, id: string): CatalogEntry {
  const entry = (JSON.parse(v1CatalogText(file)).entries as CatalogEntry[]).find(item => item.id === id);
  if (!entry) throw new Error(`Missing ${id} in ${file}`);
  return entry;
}

type Spec = { file: string; id: string; host: 'feature' | 'item' | 'weapon' | 'consumable'; feature?: string; setup?: (c: Sheet) => void; button: string };
const spellcasting = (c: Sheet) => { const trait = c.traits.find(item => item.name === 'Instinct')!; trait.spellcast = true; trait.mod = 3; };
const ENTRIES: Spec[] = [
  { file: 'classes.json', id: 'sorcerer-elemental-origin-specialization', host: 'feature', feature: 'Natural Evasion', button: 'Natural Evasion' },
  { file: 'classes.json', id: 'witch', host: 'feature', feature: 'Commune', button: 'Commune', setup: spellcasting },
  { file: 'consumables.json', id: 'vial-of-darksmoke', host: 'consumable', button: 'Add to Evasion against this attack' },
  { file: 'items.json', id: 'calming-pendant', host: 'item', button: 'Last Stress: roll d6' },
  { file: 'items.json', id: 'phobophages-circlet', host: 'item', button: 'GM spent Fear: roll d4' },
  { file: 'weapons.json', id: 'parrying-dagger', host: 'weapon', button: 'Parry' },
  { file: 'weapons.json', id: 'bladed-fan', host: 'weapon', button: 'Parry' },
  { file: 'weapons.json', id: 'buckler', host: 'weapon', button: 'Deflecting' },
  { file: 'weapons.json', id: 'eldritch-vambrace', host: 'weapon', button: 'Deflecting' },
];

describe('D2-c1 maintained entries completed by sendRoll', () => {
  it.each(ENTRIES.map(spec => [spec.id, spec] as const))('plays %s identically in v1 and v2', async (_id, spec) => {
    const entry = catalogEntry(spec.file, spec.id);
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const raw = spec.host === 'feature' ? entry.features!.find(feature => feature.name === spec.feature)!.automation! : entry.automation!;
      const category: Category = spec.host === 'feature' ? 'classes' : spec.host === 'weapon' ? 'weapons' : spec.host === 'consumable' ? 'consumables' : 'items';
      const automation = version === 1 ? raw : converted(raw, category);
      const c = character({}, version);
      c.features = [];
      if (spec.host === 'feature') c.features = [{ source: 'Class', name: spec.feature!, text: '', automation }];
      else if (spec.host === 'weapon') {
        const stats = entry.weapon!;
        c.activeWeapons.push({ name: entry.name, slot: stats.slot === 'secondary' ? 'Secondary' : 'Primary', damageType: 'phys',
          trait: stats.trait as Weapon['trait'], range: stats.range, damage: `${stats.damage.dice}${stats.damage.bonus ? `+${stats.damage.bonus}` : ''}`,
          hands: 1, tier: 1, automation });
      } else c.inventory = [{ name: entry.name, type: spec.host === 'consumable' ? 'consumable' : 'gear', qty: 2, automation }];
      c.activeArmor = { name: 'Armor', score: 3, tier: 1, major: 2, severe: 5 };
      spec.setup?.(c);
      expect(syncAutomationState(c)).toBeUndefined();
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      if (spec.host !== 'feature') { await ui.root.buttons(spec.host === 'weapon' ? 'Equipment' : 'Loot')[0].click(); await settle(); }
      const button = ui.root.buttons(spec.button)[0] ?? ui.root.buttons().find(candidate => candidate.text().startsWith(spec.button))
        ?? (() => { throw new Error(`No ${spec.button} button among ${ui.root.buttons().map(item => item.text()).join(' | ')}`); })();
      const state = [button.text(), button.disabled, button.title];
      if (!button.disabled) { await button.click(); await settle(); }
      const [request] = ui.rolls;
      // v1 consumes the stock on the sheet; v2 hands the consumption to the commit.
      const consumed = ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)
        .reduce((sum, op) => sum + (op.type === 'consumeItem' && typeof op.amount === 'number' ? op.amount : 0), 0);
      transcripts.push({ state, logs: ui.logs, net: netChange(c, before, ui.commit, version),
        qty: c.inventory.map(item => item.qty - (version === 2 ? consumed : 0)),
        request: request && { label: request.label, expression: request.expression, source: request.source, rollSource: request.rollSource,
          contributions: request.contributions?.map(part => [part.label, part.expression]) } });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { request?: unknown }).request, JSON.stringify(transcripts[0])).toBeTruthy();
  });
});

describe('D2-c1 sendRoll in an effect action (Croakroot Pad)', () => {
  it('converts the nested effect action into the same chat roll request', () => {
    const entry = catalogEntry('items.json', 'croakroot-pad');
    const automation = converted(entry.automation!, 'items') as unknown as { rules: Array<{ steps: Array<{ type: string; effect?: { automation?: { rules: Array<{ id: string; steps: Array<{ type: string; label?: string; count?: number; sides?: number }> }> } } }> }> };
    const effect = automation.rules.flatMap(rule => rule.steps).find(step => step.type === 'applyEffect')!.effect!;
    const rule = effect.automation!.rules.find(item => item.id === 'action-damage')!;
    expect(rule.steps.find(step => step.type === 'requestChatRoll')).toEqual({ type: 'requestChatRoll', label: 'Croakroot Pad: magic damage you take', count: 1, sides: 6 });
  });

  it('plays the real Croakroot Backlash effect action identically in v1 and v2', async () => {
    const entry = catalogEntry('items.json', 'croakroot-pad');
    const effect = (entry.automation!.actions![0].steps![0] as unknown as { effect: Record<string, unknown> & { name: string; kind: 'debuff'; until: string; text: string } }).effect;
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character({}, version);
      c.features = [];
      const { name, kind, until, text } = effect;
      c.effects.push((version === 1 ? { id: 'effect-1', ...effect }
        : { id: 'effect-1', name, kind, until, text, automation: convertV1Effect(effect, false).automation }) as unknown as Sheet['effects'][number]);
      expect(syncAutomationState(c)).toBeUndefined();
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      await ui.root.buttons().find(candidate => candidate.text().startsWith('Effects'))!.click();
      await settle();
      const button = ui.root.buttons().find(candidate => candidate.text().startsWith('Insight roll with Fear')) ?? (() => { throw new Error('v' + version + ': ' + ui.root.buttons().map(b => b.text()).filter(Boolean).join(' | ') + ' || ' + ui.root.text().slice(0, 600)); })();
      const state = [button.text(), button.disabled, button.title];
      await button.click();
      await settle();
      const [request] = ui.rolls;
      transcripts.push({ state, logs: ui.logs, net: netChange(c, before, ui.commit, version), effects: c.effects.map(item => item.name),
        request: request && { label: request.label, expression: request.expression, source: request.source, rollSource: request.rollSource,
          contributions: request.contributions?.map(part => [part.label, part.expression]) } });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { request?: unknown }).request, JSON.stringify(transcripts[0])).toBeTruthy();
  });
});
