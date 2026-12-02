import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule } from '../automation-v2/runtime';
import { rollTriggerViews, type V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import type { Category, Rule } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type DomainCard } from './data';
import type { Automation } from './engine';
import { postedRoll } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest } from './view';

function converted(automation: Automation, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'ward', name: 'Ward', automation }] }).entries[0].automation as unknown as Automation;
}

function character(automation: Automation, version: 1 | 2) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.stress.on = 2;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation: version === 1 ? automation : converted(automation) }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: ReturnType<typeof emptyCharacter>, bus = new SheetBus()) {
  const rolls: RollRequest[] = [];
  const logs: string[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; },
    onLog: text => logs.push(text), onV2Commit: commit }) as unknown as FakeElement;
  return { root, rolls, logs, commit, bus };
}

function catalogAutomation(file: string, name: string): Automation {
  const path = fileURLToPath(new URL(`../../../dmmap-daggerheart/${file}`, import.meta.url));
  const visit = (value: unknown): Automation | undefined => {
    if (Array.isArray(value)) {
      for (const item of value) { const result = visit(item); if (result) return result; }
    } else if (value && typeof value === 'object') {
      const object = value as Record<string, unknown>;
      if (object.name === name && object.automation) return object.automation as Automation;
      for (const item of Object.values(object)) { const result = visit(item); if (result) return result; }
    }
    return undefined;
  };
  const result = visit(JSON.parse(readFileSync(path, 'utf8')));
  if (!result) throw new Error(`Missing ${name} automation in ${file}`);
  return result;
}

/** Net Hope and Stress change of a send: v1 mutates the sheet, v2 hands its operations to the host commit. */
function netChange(c: ReturnType<typeof emptyCharacter>, before: [number, number], commit: ReturnType<typeof render>['commit'], version: 1 | 2) {
  if (version === 1) return [c.hope.on - before[0], c.stress.on - before[1]];
  const net = [0, 0];
  for (const run of commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations) {
    const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track
      ?? (op.resource as { track?: string } | undefined)?.track;
    const index = track === 'hope' ? 0 : track === 'stress' ? 1 : -1;
    if (index < 0 || typeof op.amount !== 'number') continue;
    if (op.type === 'spend') net[index] += index === 0 ? -op.amount : op.amount;
    else if (op.type === 'change') net[index] += op.amount;
  }
  return net;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('D2 real sheet and dialog parity', () => {
  it.each([
    { name: 'Adept', replacement: catalogAutomation('classes.json', 'Adept'),
      refundName: 'Honed Expertise', refund: catalogAutomation('classes.json', 'Honed Expertise') },
    { name: 'Another Specialist', replacement: { rollOptions: [{ id: 'other', label: 'Substitute', roll: 'duality',
      experience: { resource: 'stress', multiplier: 3 } }] },
    refundName: 'Another Refund', refund: { experienceRefund: { dice: '1d6', min: 5 } } },
  ])('matches rendered Experience replacement and refund for $name', async ({ name, replacement, refundName, refund }) => {
    for (const random of [0, 0.9]) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character(replacement as Automation, version);
        c.features[0].name = name;
        c.features.push({ source: 'Subclass', name: refundName, text: '',
          automation: version === 1 ? refund as Automation : converted(refund as Automation) });
        c.experiences = [{ name: 'Trail', mod: 2 }];
        expect(syncAutomationState(c)).toBeUndefined();
        const ui = render(c);
        await settle();
        await ui.root.querySelector('div.trait')!.click();
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes(name))!;
        const rowText = row.text();
        const experienceLabel = dialog.querySelectorAll('label').find(node => node.text().startsWith('Experience ('))!.text();
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
        await settle();
        expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
        expect(dialog.text()).toContain('Select an Experience to use Adept');
        const select = dialog.querySelector('select')!;
        select.value = '0';
        await select.dispatch('change');
        await settle();
        const preview = dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text();
        vi.spyOn(Math, 'random').mockReturnValue(random);
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        vi.restoreAllMocks();
        expect(ui.rolls).toHaveLength(1);
        transcripts.push({ rowText, experienceLabel, preview, expression: ui.rolls[0].expression, source: ui.rolls[0].source,
          contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression, part.notes]),
          resources: [c.hope.on, c.stress.on] });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
      expect((transcripts[0] as { resources: number[] }).resources).toEqual([4, random ? 2 : 3]);
    }
  });

  it.each([[1, 2], [2, 1]] as const)(
    'blocks combined v1/v2 Experience and option costs before clicking (%i, %i)', async (replacementVersion, costVersion) => {
      for (const [resource, remaining, chosen] of [['stress', 1, true], ['hope', 1, false]] as const) {
        const { body } = installFakeDom();
        const c = character(catalogAutomation('classes.json', 'Adept'), replacementVersion);
        c.features[0].name = 'Adept';
        const cost: Automation = { rollOptions: [{ id: 'cost', label: 'Cost', roll: 'duality', cost: { [resource]: 1 } }] };
        c.features.push({ source: 'Class', name: 'Another Cost', text: '',
          automation: costVersion === 1 ? cost : converted(cost) });
        c.experiences = [{ name: 'Trail', mod: 2 }];
        if (resource === 'stress') { c.stress.slots = 3; c.stress.on = c.stress.slots - remaining; }
        else c.hope.on = remaining;
        expect(syncAutomationState(c)).toBeUndefined();
        const ui = render(c);
        await settle();
        await ui.root.querySelector('div.trait')!.click();
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const select = dialog.querySelector('select')!; select.value = '0'; await select.dispatch('change');
        for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) {
          if (row.text().includes('Another Cost') || chosen && row.text().includes('Adept'))
            await row.querySelector('input[type="checkbox"]')!.toggle(true);
        }
        await settle();
        expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
        expect(dialog.text()).toContain(resource === 'stress' ? 'Not enough free STRESS' : 'Not enough Hope');
        expect(ui.rolls).toEqual([]);
        expect(ui.commit).not.toHaveBeenCalled();
      }
    });

  it.each([
    { name: 'missing Experience', hope: 4, stress: 2, slots: 6, exp: false, extra: undefined,
      message: 'Select an Experience to use Adept' },
    { name: 'two replacements', hope: 4, stress: 2, slots: 6, exp: true,
      extra: { id: 'other', label: 'Other', roll: 'duality', experience: { resource: 'stress' as const, multiplier: 2 } },
      message: 'Choose only one Experience cost replacement' },
    { name: 'combined Stress', hope: 4, stress: 2, slots: 3, exp: true,
      extra: { id: 'other', label: 'Other', roll: 'duality', cost: { stress: 1 } }, message: 'Not enough free STRESS' },
  ])('blocks $name before the roll is sent', async ({ hope, stress, slots, exp, extra, message }) => {
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const replacement = catalogAutomation('classes.json', 'Adept');
      const c = character(replacement, version);
      c.hope.on = hope; c.stress.on = stress; c.stress.slots = slots;
      c.experiences = [{ name: 'Trail', mod: 2 }];
      if (extra) c.features.push({ source: 'Class', name: 'Second', text: '',
        automation: version === 1 ? { rollOptions: [extra] } : converted({ rollOptions: [extra] }) });
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      if (exp) { const select = dialog.querySelector('select')!; select.value = '0'; await select.dispatch('change'); }
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row'))
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
      expect(dialog.text()).toContain(message);
      expect(ui.rolls).toEqual([]);
      expect(ui.commit).not.toHaveBeenCalled();
    }
  });

  it('uses the first eligible refund across mixed legacy and v2 features and heritage', async () => {
    for (const legacyFirst of [true, false]) {
      const { body } = installFakeDom();
      const c = character({}, 2);
      c.experiences = [{ name: 'Trail', mod: 2 }];
      const legacy = { source: 'Class', name: 'First Refund', text: '', automation: { experienceRefund: { dice: '1d4', min: 4 } } };
      const modern = { source: 'Class', name: 'Second Refund', text: '', automation: converted({ experienceRefund: { dice: '1d6', min: 5 } }) };
      c.features = legacyFirst ? [legacy, modern] : [modern, legacy];
      c.heritage = [{ source: 'Heritage', name: 'Last Refund', text: '',
        automation: converted({ experienceRefund: { dice: '1d8', min: 1 } }) }];
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const select = dialog.querySelector('select')!; select.value = '0'; await select.dispatch('change');
      vi.spyOn(Math, 'random').mockReturnValue(0);
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls[0].contributions!.find(part => part.notes?.some(note => note.label === 'Experience cost'))!.label)
        .toBe(legacyFirst ? 'First Refund: 1d4 = 1' : 'Second Refund: 1d6 = 1');
      expect(c.hope.on).toBe(3);
    }
  });

  it.each([
    ['card', false], ['card', true], ['item', false], ['item', true],
  ] as const)('preserves selected %s-option identity with own uses %s', async (kind, ownUses) => {
    const auto: Automation = { rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [4, 8, 12],
      ...(ownUses && { uses: { max: 1, per: 'scene' as const } }) }] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({}, version);
      c.features = [];
      if (kind === 'card')
        c.loadout = [{ name: 'Another Source', level: 1, domain: 'Arcana', type: 'Ability', recall: 0, text: '',
          automation: version === 1 ? auto : converted(auto, 'domain-cards') }];
      else c.inventory = [{ name: 'Another Source', type: 'gear', qty: 1,
        automation: version === 1 ? auto : converted(auto, 'items') }];
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Another Source'))!;
      const select = row.querySelector('select')!;
      select.value = '8'; await select.dispatch('change');
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      const request = ui.rolls[0];
      const tag = `option:${kind}:Another Source${ownUses ? ':roll:fortune' : ''}:fortune`;
      expect(request.source!.split(',')).toContain(tag);
      const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: request.label,
        expression: request.expression, rolls: [8, 4], total: 12, source: request.source, ref: request.ref };
      expect(postedRoll(c, message)!.roll.tags).toContain(tag);
      transcripts.push({ source: request.source, expression: request.expression,
        contributions: request.contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  it('does not duplicate a custom option label containing the base bonus for an inline input', async () => {
    const auto: Automation = { rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', value: 2,
      input: { label: 'Amount', min: 0, max: 5, default: 3 }, texts: { option: 'Fortune +2' } }] };
    const rows: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      rows.push(body.querySelector('div.dh-roll-option-row')!.text());
    }
    expect(rows[1]).toBe(rows[0]);
    expect(rows[0]).not.toContain('Fortune +2 (+2)');
  });

  it('leaves Experience unpaid on cancellation or a failed send and does not recommit v2 costs on retry', async () => {
    const { body } = installFakeDom();
    const c = character({ rollOptions: [{ id: 'other', label: 'Substitute', roll: 'duality',
      experience: { resource: 'stress', multiplier: 2 }, cost: { hope: 1 } }] }, 2);
    c.experiences = [{ name: 'Trail', mod: 2 }];
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async (request: V2CommitRequest) => {
      c.hope.on = request.runs.at(-1)!.result.state.actors.self.tracks.hope.current;
      return true;
    });
    const onRoll = vi.fn((request: RollRequest) => { rolls.push(request); return rolls.length > 1; });
    const root = renderSheetView({ character: c, onRoll, onV2Commit: commit }) as unknown as FakeElement;
    await settle();
    await root.querySelector('div.trait')!.click();
    await settle();
    let dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    let select = dialog.querySelector('select')!; select.value = '0'; await select.dispatch('change');
    await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons('Cancel')[0].click();
    expect([c.hope.on, c.stress.on]).toEqual([4, 2]);
    expect(commit).not.toHaveBeenCalled();
    await root.querySelector('div.trait')!.click();
    await settle();
    dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    select = dialog.querySelector('select')!; select.value = '0'; await select.dispatch('change');
    await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect([c.hope.on, c.stress.on]).toEqual([3, 2]);
    expect(commit).toHaveBeenCalledOnce();
    expect(dialog.text()).toContain('costs were already applied');
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect([c.hope.on, c.stress.on]).toEqual([3, 3]);
    expect(commit).toHaveBeenCalledOnce();
    expect(rolls).toHaveLength(2);
  });

  it.each([
    { name: 'Found Family', auto: catalogAutomation('communities.json', 'Found Family'), kind: 'action',
      control: 'Ally Experience bonus', value: '6' },
    { name: 'Another Selector', auto: { rollOptions: [{ id: 'reuse', label: 'Adapt', roll: 'action', dice: '2d8+1',
      dieSizes: [4, 10, 20], input: { label: 'Amount', default: 2, min: 0, max: 8 } }] }, kind: 'action',
      control: 'Class - Ward - Adapt die size', value: '10' },
  ])('matches rendered selector and outgoing roll for $name', async ({ auto, kind, control, value }) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto as Automation, version);
      c.traits.find(trait => trait.name === 'Finesse')!.mod = 3;
      c.traits.find(trait => trait.name === 'Agility')!.mod = 3;
      c.traits.find(trait => trait.name === 'Strength')!.mod = 1;
      c.activeWeapons.push({ name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength',
        range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
      const ui = render(c);
      await settle();
      if (kind === 'damage') expect(ui.bus.damage?.('Sword')).toBe(true);
      else if (kind === 'attack') {
        await ui.root.buttons('Equipment')[0].click();
        await settle();
        await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
      }
      else await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Ward'))!;
      const controls = row.querySelectorAll('input[type="number"], select').map(node => ({
        label: node.ariaLabel, value: node.value, min: node.min, max: node.max,
        options: node.querySelectorAll('option').map(option => [option.value, option.text()]),
      }));
      const chosen = row.querySelectorAll('input[type="number"], select').find(node => node.ariaLabel === control)!;
      chosen.value = value;
      await chosen.dispatch(chosen.tag === 'select' ? 'change' : 'input');
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const preview = dialog.querySelectorAll('div.muted').map(node => node.text())
        .find(text => text.startsWith('Modifier') || /\d+d\d+/.test(text) && !text.startsWith('Duality'))!;
      const rowText = row.text();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      transcripts.push({ controls, rowText, preview, expression: ui.rolls[0].expression,
        source: ui.rolls[0].source, contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  it('renders the real Hero’s Powder die sizes and uses the selected die in critical damage', async () => {
    const original = catalogAutomation('consumables.json', 'Hero’s Powder').actions![0].steps!
      .find(step => step.effect?.name === 'Hero’s Powder')!.effect!.rollOptions![0];
    const { endEffect: _hostRemoval, ...option } = original;
    const auto: Automation = { rollOptions: [{ ...option, roll: 'damage' }] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.activeWeapons.push({ name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength',
        range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.('Sword', true)).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Ward'))!;
      const select = row.querySelector('select')!;
      const controls = [select.value, select.querySelectorAll('option').map(choice => [choice.value, choice.text()])];
      select.value = '10'; await select.dispatch('change');
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const preview = dialog.querySelectorAll('div.muted').find(node => /\d+d\d+/.test(node.text()))!.text();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      transcripts.push({ controls, row: row.text(), preview, expression: ui.rolls[0].expression,
        contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { controls: unknown[] }).controls[0]).toBe('4');
  });

  it('uses the pre-payment snapshot for a later selected inline option while chaining actual costs', async () => {
    const auto: Automation = { resources: [{ id: 'tide', label: 'Tide', initial: 3 }], rollOptions: [
      { id: 'pay', label: 'Pay', roll: 'action', cost: { tide: 1 } },
      { id: 'boost', label: 'Boost', roll: 'action', resourceMultiplier: { resource: 'tide', value: 2 },
        input: { label: 'Amount', min: 0, max: 5, default: 2 } },
    ] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.resources = { tide: 3 };
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row'))
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const preview = dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      transcripts.push({ preview, expression: ui.rolls[0].expression,
        contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) });
      if (version === 2) {
        expect(ui.commit).toHaveBeenCalledOnce();
        const runs = ui.commit.mock.calls[0][0].runs;
        expect(runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'spend', amount: 1 }));
        expect(runs[1].folded).toContainEqual(expect.objectContaining({ type: 'rollModifier', value: 6 }));
      }
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { preview: string }).preview).toBe('Modifier +6');
  });

  it('blocks combined custom-resource costs of selected inline options before clicking', async () => {
    const auto: Automation = { resources: [{ id: 'tide', label: 'Tide', initial: 1 }], rollOptions: [
      { id: 'first', label: 'First', roll: 'action', input: { label: 'Amount', min: 1, max: 2, default: 1 }, cost: { tide: 1 } },
      { id: 'second', label: 'Second', roll: 'action', input: { label: 'Amount', min: 1, max: 2, default: 1 }, cost: { tide: 1 } },
    ] };
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.resources = { tide: 1 };
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row'))
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
      expect(dialog.text()).toContain('Not enough Tide');
      expect(ui.rolls).toEqual([]);
      expect(ui.commit).not.toHaveBeenCalled();
    }
  });

  it('blocks combined shared uses of selected inline options before clicking', async () => {
    const auto: Automation = { uses: { max: 1, per: 'scene' }, rollOptions: [
      { id: 'first', label: 'First', roll: 'action', input: { label: 'Amount', min: 1, max: 2, default: 1 } },
      { id: 'second', label: 'Second', roll: 'action', input: { label: 'Amount', min: 1, max: 2, default: 1 } },
    ] };
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row'))
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
      expect(dialog.text()).toContain('not enough uses left');
      expect(ui.rolls).toEqual([]);
      expect(ui.commit).not.toHaveBeenCalled();
    }
  });

  it('blocks combined inventory consumption of selected inline options before clicking', async () => {
    const auto: Automation = { rollOptions: [
      { id: 'first', label: 'First', roll: 'action', dieSizes: [6, 8], consumeItem: true },
      { id: 'second', label: 'Second', roll: 'action', dieSizes: [6, 8], consumeItem: true },
    ] };
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({}, version);
      c.features = [];
      c.inventory = [{ name: 'Another Tonic', type: 'gear', qty: 1,
        automation: version === 1 ? auto : converted(auto, 'items') }];
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row'))
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
      expect(dialog.text()).toContain('Another Tonic: not enough inventory');
      expect(ui.rolls).toEqual([]);
      expect(ui.commit).not.toHaveBeenCalled();
    }
  });

  it('shows the same inventory-consumption note on an inline die-size option', async () => {
    const auto: Automation = { rollOptions: [
      { id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [6, 8], consumeItem: true, required: true },
    ] };
    const rows: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({}, version);
      c.features = [];
      c.inventory = [{ name: 'Another Tonic', type: 'gear', qty: 2,
        automation: version === 1 ? auto : converted(auto, 'items') }];
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      rows.push(body.querySelector('div.dh-roll-option-row')!.text());
    }
    expect(rows[1]).toBe(rows[0]);
    expect(rows[0]).toContain('Uses up 1 Another Tonic (2 left); required');
  });

  /** Opens the roll dialog of the first trait, ticks every option row and Experience, and plays the roll: what the player sees and sends. */
  async function playTrait(c: ReturnType<typeof emptyCharacter>, experience: boolean) {
    const { body } = installFakeDom();
    expect(syncAutomationState(c)).toBeUndefined();
    const ui = render(c);
    await settle();
    await ui.root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    if (experience) { const select = dialog.querySelector('select')!; select.value = '0'; await select.dispatch('change'); }
    for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) {
      const box = row.querySelector('input[type="checkbox"]')!;
      if (!box.checked && !box.disabled) await box.toggle(true);
    }
    await settle();
    const preview = dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))?.text();
    const send = dialog.buttons('Roll to chat')[0];
    const blocked = send.disabled ? dialog.querySelector('div.error')?.text() : undefined;
    if (!blocked) { await send.click(); await settle(); }
    return { preview, blocked, rows: dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text()),
      request: ui.rolls[0] && { expression: ui.rolls[0].expression, contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression, part.notes]) } };
  }

  it('matches the trait selector with the same-source and cross-source passive trait modifiers a v2 source adds', async () => {
    const choice = { id: 'choice', label: 'Choice', roll: 'action' as const, traitChoices: ['Finesse', 'Agility'] as Array<'Finesse' | 'Agility'> };
    const modifier: Automation = { modifiers: [{ stat: 'trait.Agility', value: 4 }] };
    for (const layout of ['same', 'other'] as const) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const auto: Automation = layout === 'same' ? { ...modifier, rollOptions: [choice] } : { rollOptions: [choice] };
        const c = character(auto, version);
        if (layout === 'other') c.features.push({ source: 'Class', name: 'Another Modifier', text: '',
          automation: version === 1 ? modifier : converted(modifier) });
        const played = await playTrait(c, false);
        expect(played.blocked).toBeUndefined();
        expect(played.preview).toContain('Modifier +8');
        transcripts.push(played);
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
    }
  });

  it.each([
    ['die sizes', { rollOptions: [{ id: 'choice', label: 'Choice', roll: 'action', dieSizes: [6, 8] }] }, false],
    ['numeric input', { rollOptions: [{ id: 'choice', label: 'Choice', roll: 'action',
      input: { label: 'Amount', min: 0, max: 5, default: 1 } }] }, false],
    ['Experience replacement', { rollOptions: [{ id: 'choice', label: 'Choice', roll: 'action',
      experience: { resource: 'stress', multiplier: 2 } }] }, true],
    ['Experience refund', { experienceRefund: { dice: '1d6', min: 5 } }, true],
  ])('matches %s alongside same-source and cross-source passive sheet stats', async (_label, fields, experience) => {
    const modifier: Automation = { modifiers: [{ stat: 'trait.Agility', value: 4 }] };
    for (const layout of ['same', 'other'] as const) {
      for (const random of [0, 0.9]) {
        const transcripts: unknown[] = [];
        for (const version of [1, 2] as const) {
          const auto = (layout === 'same' ? { ...modifier, ...fields } : fields) as Automation;
          const c = character(auto, version);
          if (layout === 'other') c.features.push({ source: 'Class', name: 'Another Modifier', text: '',
            automation: version === 1 ? modifier : converted(modifier) });
          c.experiences = [{ name: 'Trail', mod: 2 }];
          vi.spyOn(Math, 'random').mockReturnValue(random);
          const played = await playTrait(c, experience);
          vi.restoreAllMocks();
          expect(played.blocked).toBeUndefined();
          expect(played.preview).toContain('Modifier +');
          transcripts.push({ ...played, resources: [c.hope.on, c.stress.on] });
        }
        expect(transcripts[1]).toEqual(transcripts[0]);
      }
    }
  });

  it('allows a v1 passive modifier with a converted option and preserves the preview', async () => {
    const transcripts: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [6, 8] }] }, version);
      c.features.push({ source: 'Class', name: 'Another Modifier', text: '',
        automation: { modifiers: [{ stat: 'trait.Agility', value: 4 }] } });
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
      transcripts.push(dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text());
    }
    expect(transcripts).toEqual(['Modifier +4; extra dice 1d6', 'Modifier +4; extra dice 1d6']);
  });

  it('folds a passive modifier added after the dialog opened into the staged roll, as v1 does', async () => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const modifier: Automation = { modifiers: [{ stat: 'trait.Agility', value: 4 }] };
      const c = character({ rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [6, 8] }] }, version);
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
      c.features.push({ source: 'Class', name: 'Another Modifier', text: '', automation: version === 1 ? modifier : converted(modifier) });
      expect(syncAutomationState(c)).toBeUndefined();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      transcripts.push({ expression: ui.rolls[0].expression, contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  it.each([true, false])('applies nested passive modifiers only while their condition holds (%s)', async active => {
    const modifier: Automation = { modifiers: [{ stat: 'trait.Agility', value: 4 }] };
    const previews: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [6, 8] }] }, version);
      if (version === 1) { if (active) c.features.push({ source: 'Class', name: 'Another Nested Modifier', text: '', automation: modifier }); }
      else {
        const automation = converted(modifier);
        const passive = (automation as unknown as { rules: Rule[] }).rules.find(rule => rule.steps.some(step => step.type === 'modify'))!;
        passive.steps = [{ type: 'branch', condition: active, then: passive.steps }];
        c.features.push({ source: 'Class', name: 'Another Nested Modifier', text: '', automation });
      }
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
      previews.push(dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text());
    }
    expect(previews).toEqual(previews.map(() => `Modifier ${active ? '+4' : '+0'}; extra dice 1d6`));
  });

  it('does not block a converted option for passive modifiers on vaulted cards or empty inventory', async () => {
    const transcripts: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const modifier: Automation = { modifiers: [{ stat: 'trait.Agility', value: 4 }] };
      const c = character({ rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [6, 8] }] }, version);
      c.vault = [{ name: 'Another Vaulted Modifier', level: 1, domain: 'Arcana', type: 'Ability', recall: 0, text: '',
        automation: version === 1 ? modifier : converted(modifier, 'domain-cards') }];
      c.inventory = [{ name: 'Another Empty Modifier', type: 'gear', qty: 0,
        automation: version === 1 ? modifier : converted(modifier, 'items') }];
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
      transcripts.push(dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text());
    }
    expect(transcripts).toEqual(['Modifier +0; extra dice 1d6', 'Modifier +0; extra dice 1d6']);
  });

  it('folds an active effect that carries a v2 passive modifier into a converted option, as v1 does', async () => {
    const modifier: Automation = { modifiers: [{ stat: 'trait.Agility', value: 4 }] };
    const previews: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ id: 'fortune', label: 'Fortune', roll: 'action', dieSizes: [6, 8] }] }, version);
      const effect = { id: 'effect-modifier', name: 'Another Effect', kind: 'buff' as const, until: 'manual' as const,
        ...(version === 1 ? { modifiers: modifier.modifiers } : { automation: converted(modifier) }) };
      c.effects.push(effect);
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
      previews.push(dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text());
    }
    expect(previews).toEqual(['Modifier +4; extra dice 1d6', 'Modifier +4; extra dice 1d6']);
  });

  it.each([undefined, 8, 21, 1.5])('matches attack-Fear input initialization for %s', async fear => {
    const original = catalogAutomation('classes.json', 'Venomancer').rollOptions![0];
    const auto: Automation = { resources: [{ id: 'poison', label: 'Poison', initial: 3 }], rollOptions: [original] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.resources = { poison: 3 };
      c.activeWeapons.push({ name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength',
        range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.('Sword', false, fear)).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Fear Leaf'))!;
      const input = row.querySelector('input[type="number"]')!;
      const initial = input.value;
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+/.test(text))!;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      transcripts.push({ row: row.text(), initial, preview, expression: ui.rolls[0].expression,
        contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { initial: string }).initial).toBe(fear === 8 ? '8' : '1');
  });

  it('renders the same amount-then-confirm dialog sequence as v1 and cancels either dialog without a report or commit', async () => {
    const auto: Automation = { actions: [{ id: 'mend', label: 'Mend', confirm: 'Spend now?',
      selectAmount: { resource: 'hope', label: 'Hope to spend' }, cost: { hope: '@amount' },
      steps: [{ op: 'clear', resource: 'stress', amount: '@amount' }] }] };
    type Transcript = { dialogs: unknown[]; logs: string[]; state: number[]; button: unknown[] };
    const run = async (version: 1 | 2, cancelAt: string): Promise<Transcript & { commits: number }> => {
      const { body } = installFakeDom();
      const c = character(auto, version);
      const ui = render(c);
      await settle();
      const button = ui.root.buttons('Mend')[0];
      const transcript: Transcript = { dialogs: [], logs: ui.logs, state: [], button: [button.text(), button.disabled, button.title] };
      void button.click();
      await settle();
      const amount = openDialog(body)!;
      const input = amount.querySelector('input')!;
      transcript.dialogs.push({ className: amount.className, text: amount.text(),
        input: [input.type, input.ariaLabel, input.min, input.max, input.value] });
      if (cancelAt === 'amount') await amount.buttons('Cancel')[0].click();
      else {
        input.value = '2';
        await amount.buttons('Continue')[0].click();
        await settle();
        const confirm = openDialog(body)!;
        transcript.dialogs.push({ className: confirm.className, text: confirm.text() });
        await confirm.buttons(cancelAt === 'confirm' ? 'Cancel' : 'Continue')[0].click();
      }
      await settle();
      transcript.dialogs.push(openDialog(body)?.className ?? 'closed');
      const staged = (ui.commit.mock.calls[0]?.[0].runs ?? []).flatMap(run => run.result.operations) as Array<{
        resource?: { resource?: { track?: string } }; after?: number }>;
      const after = (track: string, current: number) =>
        staged.filter(op => op.resource?.resource?.track === track).at(-1)?.after ?? current;
      transcript.state = [after('hope', c.hope.on), after('stress', c.stress.on)];
      return { ...transcript, commits: ui.commit.mock.calls.length };
    };
    for (const cancelAt of ['amount', 'confirm', 'never']) {
      const { commits: v1Commits, ...v1 } = await run(1, cancelAt);
      const { commits: v2Commits, ...v2 } = await run(2, cancelAt);
      expect(v2, cancelAt).toEqual(v1);
      expect(v1Commits).toBe(0);
      expect(v2Commits).toBe(cancelAt === 'never' ? 1 : 0);
      expect(v1.dialogs[0]).toMatchObject({ className: 'dh dh-rolldlg', text: 'MendHope to spendCancelContinue',
        input: ['number', 'Hope to spend', '1', '4', '1'] });
      if (cancelAt === 'never') {
        expect(v1.dialogs[1]).toEqual({ className: 'app-message-dialog', text: 'MendSpend now?CancelContinue' });
        expect(v1.logs.at(-1)).toContain('spent 2 Hope');
        expect(v1.logs.at(-1)).toContain('cleared 2 Stress');
        expect(v1.state).toEqual([2, 0]);
      } else {
        expect(v1.logs).toEqual([]);
        expect(v1.state).toEqual([4, 2]);
      }
    }
  });
  it('preserves highest-trait button labels and disables missing Spellcast before clicking', async () => {
    const auto: Automation = { actions: [
      { id: 'attack', label: 'Strike', actionRoll: { trait: 'highest', attack: true }, cost: { hope: 1 } },
      { id: 'cast', label: 'Cast', actionRoll: { trait: 'spellcast' } },
    ] };
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(auto, version);
      c.traits.find(trait => trait.name === 'Strength')!.mod = 3;
      const ui = render(c);
      await settle();
      expect(ui.root.buttons('Attack +3 (Strength)')).toHaveLength(1);
      const cast = ui.root.buttons('Cast')[0];
      expect([cast.disabled, cast.title]).toEqual([true, 'No Spellcast trait is available']);
      await cast.click();
      expect(ui.rolls).toEqual([]);
      expect(ui.commit).not.toHaveBeenCalled();
    }
  });

  it('renders quantity inline with v1 per-unit previews, updates the total, and sends without a later amount dialog', async () => {
    const auto: Automation = { rollOptions: [{ id: 'boost', label: 'Boost', roll: 'action', value: 2, dice: '1d8',
      quantity: { resource: 'hope', label: 'Hope to spend' }, cost: { hope: 1 } }] };
    const rows: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const ui = render(character(auto, version));
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Boost'))!;
      rows.push(row.text());
      const input = row.querySelector('input[type="number"]')!;
      expect([input.min, input.max, input.value, input.ariaLabel]).toEqual(['1', '4', '1', 'Hope to spend']);
      expect(input.parentElement!.className).toBe('dh-roll-option-control');
      input.value = '2';
      await input.dispatch('input');
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.text()).toContain('Modifier +4; extra dice 2d8');
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(openDialog(body)).toBeUndefined();
      expect(ui.rolls).toHaveLength(1);
      expect(ui.rolls[0].expression).toContain('+4+2d8');
      if (version === 2) {
        expect(ui.commit).toHaveBeenCalledOnce();
        expect(ui.commit.mock.calls[0][0].runs[0].result.operations.find(op => op.type === 'spend')?.amount).toBe(2);
      }
    }
    expect(rows[1]).toBe(rows[0]);
  });

  it.each([{ hope: 4, amount: '0' }, { hope: 4, amount: '1.5' }, { hope: 4, amount: '5' },
    { hope: 0, amount: '1' }])('matches inline quantity boundary blockers: %j', async ({ hope, amount }) => {
    const auto: Automation = { rollOptions: [{ id: 'boost', label: 'Boost', roll: 'action', value: 2,
      quantity: { resource: 'hope', label: 'Hope to spend' } }] };
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.hope.on = hope;
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Boost'))!;
      expect(row.querySelector('input[type="checkbox"]')!.disabled).toBe(false);
      const input = row.querySelector('input[type="number"]')!;
      input.value = amount;
      await input.dispatch('input');
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
      expect(dialog.text()).toContain(`Hope to spend: choose a whole number from 1 to ${hope}`);
      expect(ui.rolls).toEqual([]);
      expect(ui.commit).not.toHaveBeenCalled();
    }
  });

  it('blocks exclusive selections before sending, including mixed v1/v2 rows', async () => {
    const { body } = installFakeDom();
    const auto: Automation = { rollOptions: [{ id: 'boost', label: 'Boost', roll: 'action', value: 2, exclusive: 'payment' }] };
    const c = character(auto, 2);
    c.features.push({ source: 'Class', name: 'Legacy', text: '',
      automation: { rollOptions: [{ id: 'other', label: 'Other', roll: 'action', value: 1, exclusive: 'payment' }] } });
    const ui = render(c);
    await settle();
    await ui.root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    for (const label of ['Boost', 'Other']) {
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes(label))!;
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
    }
    await settle();
    expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
    expect(dialog.text()).toContain('Choose only one cost or bonus from each exclusive group');
    expect(ui.rolls).toEqual([]);
  });

  it.each([
    { traitValue: 'Strength' as const },
    { derivedProficiency: true },
    { resourceMultiplier: { resource: 'tide', value: 2 } },
    { value: 4, traitValue: 'Strength' as const, derivedProficiency: true, resourceMultiplier: { resource: 'tide', value: 2 } },
  ])('preserves per-unit row text separately from the unscaled alternative bonus: %j', async bonus => {
    const auto: Automation = { resources: [{ id: 'tide', label: 'Tide', initial: 3 }],
      rollOptions: [{ id: 'boost', label: 'Boost', roll: 'action', quantity: { resource: 'hope', label: 'Hope' }, ...bonus }] };
    const rows: string[] = [];
    const previews: string[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.traits.find(trait => trait.name === 'Strength')!.mod = 3;
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Boost'))!;
      rows.push(row.text());
      const input = row.querySelector('input[type="number"]')!;
      input.value = '2';
      await input.dispatch('input');
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      previews.push(dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))!.text());
    }
    expect(rows[1]).toBe(rows[0]);
    expect(previews[1]).toBe(previews[0]);
  });

  it.each(['feature', 'card', 'spell'] as const)('preserves %s action identity through the live roll and posted reconstruction', async kind => {
    const { body } = installFakeDom();
    const auto: Automation = { actions: [{ id: 'cast', label: 'Cast Ward', actionRoll: { trait: 'Instinct' } }] };
    const c = character(auto, 2);
    let tag = 'feat:Ward';
    if (kind !== 'feature') {
      c.features = [];
      const card: DomainCard = { name: 'Ward', level: 1, domain: 'Arcana', type: 'Spell', recall: 0, text: '',
        automation: converted(auto, 'domain-cards') };
      if (kind === 'spell') {
        card.name = 'Grimoire';
        card.type = 'Grimoire';
        card.automation = undefined;
        card.spells = [{ name: 'Ward', text: '', automation: converted(auto, 'domain-cards') }];
      }
      c.loadout = [card];
      tag = kind === 'spell' ? 'card:Grimoire/Ward' : 'card:Ward';
    }
    expect(syncAutomationState(c)).toBeUndefined();
    const ui = render(c);
    await settle();
    if (kind !== 'feature') await ui.root.buttons('Domain Cards')[0].click();
    await settle();
    void ui.root.buttons('Cast Ward')[0].click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    const tags = ui.rolls[0].source!.split(',');
    expect(tags).toContain(tag);
    if (kind !== 'feature') expect(tags).toContain(`featureAction:${tag}:cast`);
    const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Cast Ward',
      expression: '1d12+1d12', rolls: [8, 4], total: 12, source: ui.rolls[0].source, ref: ui.rolls[0].ref };
    const posted = postedRoll(c, message)!;
    expect(posted.roll.tags).toEqual(tags);
    const source = sheetSources(c).sources[0];
    const matching = { ...source, automation: convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes',
      entries: [{ id: 'after', name: 'After', automation: { rollTriggers: [{ id: 'after', label: 'After',
        on: kind === 'feature' ? tag : `featureAction:${tag}:cast` }] } }] }).entries[0].automation! };
    const ctx = sheetContext(c);
    expect(await rollTriggerViews(ctx, [matching], posted.roll, posted.meta, () => ({ actor: c.name }))).toHaveLength(1);
    expect((await runRule(ctx, matching, 'trigger-after', { roll: posted.roll })).status).toBe('completed');
    expect(await rollTriggerViews(ctx, [matching], { ...posted.roll, tags: ['action', 'trait:Instinct'] },
      posted.meta, () => ({ actor: c.name }))).toEqual([]);
    ui.bus.deliverRoll(message);
    await settle();
  });

  it.each([false, true])('supplies prose Spellcast difficulty before sending (nested=%s)', async nested => {
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({}, version);
      c.features = [];
      c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
      const auto: Automation = { spellcastDifficulty: 15 };
      const card: DomainCard = { name: 'Ward', level: 1, domain: 'Arcana', type: nested ? 'Grimoire' : 'Spell',
        recall: 0, spellcast: 'Instinct', text: nested ? '' : 'Make a Spellcast roll.',
        ...(nested ? { spells: [{ name: 'Ward Spell', text: 'Make a Spellcast roll.',
          automation: version === 1 ? auto : converted(auto, 'domain-cards') }] }
          : { automation: version === 1 ? auto : converted(auto, 'domain-cards') }) };
      c.loadout = [card];
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.buttons('Domain Cards')[0].click();
      await settle();
      await ui.root.buttons('Spellcast roll')[0].click();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls[0].difficulty).toBe(15);
    }
  });

  it.each([{ marked: 0, hope: 4 }, { marked: 1, hope: 4 }, { marked: 1, hope: 2 }])(
    'previews the base cost, pays the conditioned cost and blocks like v1 on a conditioned option row: %j', async ({ marked, hope }) => {
      const auto: Automation = { rollOptions: [{ id: 'pay', label: 'Pay', roll: 'action', value: 1, cost: { hope: 1 },
        costConditions: [{ markedHp: 1, cost: { hope: 3 } }] }] };
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character(auto, version);
        c.hope.on = hope;
        c.hp.slots = 6;
        c.hp.on = marked;
        const ui = render(c);
        await settle();
        await ui.root.querySelector('div.trait')!.click();
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Pay'))!;
        const check = row.querySelector('input[type="checkbox"]')!;
        const rowText = row.text();
        const disabled = check.disabled;
        let blocked: string | undefined;
        if (!disabled) {
          await check.toggle(true);
          await settle();
          blocked = dialog.buttons('Roll to chat')[0].disabled ? dialog.text() : undefined;
          if (!blocked) { await dialog.buttons('Roll to chat')[0].click(); await settle(); }
        }
        transcripts.push({ rowText, disabled, blocked: blocked?.includes('Not enough Hope'), sent: ui.rolls.length,
          net: netChange(c, [hope, c.stress.on], ui.commit, version) });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
      expect(transcripts[0]).toMatchObject({ rowText: expect.stringContaining('(1 Hope)') });
      expect(transcripts[0]).toMatchObject(marked && hope < 3 ? { sent: 0 } : { sent: 1, net: [-(marked ? 3 : 1), 0] });
      if (marked && hope < 3) expect(transcripts[0]).toMatchObject({ rowText: expect.stringContaining('(1 Hope)') });
    });

  it.each([0, 0.9])('rolls an option table on send and applies its steps like v1 (random %s)', async random => {
    const auto: Automation = { rollOptions: [{ id: 'omen', label: 'Omen', roll: 'action', value: 1, table: { dice: '1d2', outcomes: [
      { min: 1, text: 'Calm', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] },
      { min: 2, text: 'Storm', steps: [{ op: 'mark', resource: 'stress', amount: 2 }] }] } }] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      c.hope.slots = 6;
      c.stress.slots = 6;
      const before: [number, number] = [c.hope.on, c.stress.on];
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Omen'))!;
      const spy = vi.spyOn(Math, 'random').mockReturnValue(random);
      // v2 rolls table dice with the platform CSPRNG: map the same extremes onto it (0 -> face 1, 0.9 -> top face).
      const secure = vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(<T extends ArrayBufferView>(array: T) => {
        (array as unknown as Uint32Array)[0] = random ? 0xffffffff : 0;
        return array;
      });
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      spy.mockRestore();
      secure.mockRestore();
      transcripts.push({ rowText: row.text(), sent: ui.rolls.length, expression: ui.rolls[0]?.expression,
        net: netChange(c, before, ui.commit, version), logs: ui.logs.length });
    }
    expect((transcripts[0] as { net: number[] }).net).toEqual(random ? [0, 2] : [1, 0]);
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  describe('option tables are fixed per roll attempt', () => {
    const table = { dice: '1d2', outcomes: [
      { min: 1, text: 'Calm', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] },
      { min: 2, text: 'Storm', steps: [{ op: 'mark', resource: 'stress', amount: 2 }] }] };
    /** Alternates the platform random source between the lowest and highest face on every call. */
    const alternating = (startHigh = false) => {
      let calls = startHigh ? 1 : 0;
      return vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(<T extends ArrayBufferView>(array: T) => {
        (array as unknown as Uint32Array)[0] = calls++ % 2 ? 0xffffffff : 0;
        return array;
      });
    };
    const open = async (auto: Automation, tweak?: (c: ReturnType<typeof emptyCharacter>) => void) => {
      const { body } = installFakeDom();
      const c = character(auto, 2);
      if (tweak) { tweak(c); expect(syncAutomationState(c)).toBeUndefined(); }
      c.hope.slots = 6;
      c.stress.slots = 6;
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      return { ui, dialog };
    };

    const omen = { rollOptions: [{ id: 'omen', label: 'Omen', roll: 'action', value: 1, table }] } as unknown as Automation;
    const tableOutcomes = (commit: ReturnType<typeof render>['commit']) =>
      commit.mock.calls.map(call => call[0].runs[0].result.operations.find(op => op.type === 'table')?.outcome);

    it('commits nothing before the send and runs the table once after it, with no report (v1 order)', async () => {
      const secure = alternating();
      const { ui, dialog } = await open(omen);
      const order: string[] = [];
      ui.commit.mockImplementation(async () => { order.push(`commit after ${ui.rolls.length} roll(s)`); return true; });
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      expect(order).toEqual(['commit after 1 roll(s)']);
      const request = ui.commit.mock.calls[0][0];
      expect(request.reports).toEqual([]);
      expect(request.runs.map(run => run.label)).toEqual([expect.stringContaining('Omen')]);
      expect(ui.logs).toEqual([]);
      secure.mockRestore();
    });

    it('pays a costed table option before the send, so a rejected post-send commit leaves no unpaid bonus in chat', async () => {
      const secure = alternating();
      const { ui, dialog } = await open({ rollOptions: [{ id: 'omen', label: 'Omen', roll: 'action', value: 1, cost: { hope: 1 }, table }] } as unknown as Automation);
      const order: string[] = [];
      ui.commit.mockImplementationOnce(async () => { order.push(`pay after ${ui.rolls.length}`); return true; })
        .mockImplementationOnce(async () => { order.push(`table after ${ui.rolls.length}`); return false; });
      void dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(order).toEqual(['pay after 0', 'table after 1']);
      expect(ui.rolls[0].expression).toMatch(/\+1$/);
      const [paid, after] = ui.commit.mock.calls.map(call => call[0].runs[0].result.operations.map(op => op.type));
      expect(paid).toEqual(['spend']);
      expect(after).toEqual(expect.arrayContaining(['table']));
      expect(after).not.toContain('spend');
      const body = (globalThis as unknown as { document: { body: FakeElement } }).document.body;
      await openDialog(body)!.buttons('Cancel')[0].click();
      await settle();
      expect(ui.commit).toHaveBeenCalledTimes(2);
      secure.mockRestore();
    });

    it('replays the first table result when a declined post-send commit is retried, and gives up on cancel', async () => {
      for (const retry of [true, false]) {
        const secure = alternating();
        const { ui, dialog } = await open(omen);
        ui.commit.mockResolvedValueOnce(false);
        void dialog.buttons('Roll to chat')[0].click();
        await settle();
        expect(ui.rolls).toHaveLength(1);
        const body = (globalThis as unknown as { document: { body: FakeElement } }).document.body;
        const prompt = openDialog(body)!;
        expect(prompt.text()).toContain('the roll was already sent');
        await prompt.buttons(retry ? 'Try again' : 'Cancel')[0].click();
        await settle();
        const outcomes = tableOutcomes(ui.commit);
        expect(outcomes).toHaveLength(retry ? 2 : 1);
        if (retry) expect(outcomes[1]).toBe(outcomes[0]);
        expect(ui.rolls).toHaveLength(1);
        secure.mockRestore();
      }
    });

    it('runs the table only after a retried send succeeds, with the faces staging drew, and never on cancel', async () => {
      const secure = alternating();
      const { body } = installFakeDom();
      const c = character(omen, 2);
      c.hope.slots = 6;
      c.stress.slots = 6;
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      let online = false;
      const rolls: RollRequest[] = [];
      const root = renderSheetView({ character: c, onRoll: request => { if (online) rolls.push(request); return online; },
        onV2Commit: commit }) as unknown as FakeElement;
      await settle();
      await root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelectorAll('div.dh-roll-option-row')[0].querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(dialog.text()).toContain('Not connected');
      expect(commit).not.toHaveBeenCalled();
      online = true;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(rolls).toHaveLength(1);
      expect(commit).toHaveBeenCalledOnce();
      // The first staging drew the low face (alternating source starts low); the retry replayed it.
      expect(tableOutcomes(commit)).toEqual([0]);
      secure.mockRestore();

      const cancelled = await open(omen);
      await cancelled.dialog.buttons('Cancel')[0].click();
      await settle();
      expect(cancelled.ui.commit).not.toHaveBeenCalled();
    });

    it('replays a failing table outcome instead of letting a retry roll again', async () => {
      const secure = alternating(true);
      const { ui, dialog } = await open({ rollOptions: [{ id: 'omen', label: 'Omen', roll: 'action', value: 1, table }] } as unknown as Automation,
        c => {
          // The high face's steps cannot be paid (unpayable at staging, while the low-face availability dry run still passes); a
          // retry must not get a second chance at the low face.
          const step = (c.features[0].automation as unknown as { rules: Array<{ steps: Array<{ type: string }> }> }).rules[0].steps
            .find(item => item.type === 'table') as unknown as
            { outcomes: Array<{ steps: unknown[] }> };
          step.outcomes[1].steps.push({ type: 'spend', resource: { track: 'hope' }, amount: 99 });
        });
      const texts: string[] = [];
      for (let attempt = 0; attempt < 3; attempt++) {
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        texts.push(dialog.text());
      }
      expect(ui.rolls).toEqual([]);
      expect(texts[0]).toContain('Could not use');
      expect(texts[1]).toBe(texts[0]);
      expect(texts[2]).toBe(texts[0]);
      secure.mockRestore();
    });

    it('pays a table option\'s cost with the action before a requested roll, and commits its table with the rest after it', async () => {
      const secure = alternating();
      const { body } = installFakeDom();
      const c = character({ actions: [{ id: 'cast', label: 'Cast Ward', cost: { hope: 1 }, actionRoll: { trait: 'Instinct' } }] }, 2);
      c.features.push({ source: 'Class', name: 'Omen', text: '', automation: converted({ rollOptions: [{ id: 'omen',
        label: 'Omen', roll: 'action', value: 1, cost: { hope: 1 }, table }] } as unknown as Automation) });
      c.hope.slots = 6;
      c.stress.slots = 6;
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      void ui.root.buttons('Cast Ward (1 Hope)')[0].click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Omen'))!;
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      // Before the post: the action's cost and the option's cost (the steps before its table), in one batch, no table yet.
      expect(ui.commit).toHaveBeenCalledOnce();
      const paid = ui.commit.mock.calls[0][0].runs[0].result.operations;
      expect(paid.filter(op => op.type === 'spend').map(op => [op.before, op.after])).toEqual([[4, 3], [3, 2]]);
      expect(paid.some(op => op.type === 'table')).toBe(false);
      ui.bus.deliverRoll({ id: 1, ts: 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Instinct', expression: '1d12+1d12',
        rolls: [8, 4], total: 12, source: ui.rolls[0].source, ref: ui.rolls[0].ref,
        breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }] } as RollMessage);
      await settle();
      // After it: the table (joined once the roll was sent) and the rest of the action, starting from the paid state.
      expect(ui.commit).toHaveBeenCalledTimes(2);
      const rest = ui.commit.mock.calls[1][0].runs[0];
      expect(rest.before).toEqual(ui.commit.mock.calls[0][0].runs[0].result.state);
      const operations = rest.result.operations;
      expect(operations.some(op => op.type === 'spend')).toBe(false);
      expect(operations.map(op => op.type)).toEqual(expect.arrayContaining(['requestRoll', 'table']));
      expect(operations.findIndex(op => op.type === 'table')).toBeLessThan(operations.findIndex(op => op.type === 'requestRoll'));
      secure.mockRestore();
    });
  });

  it('sums two selected conditioned options like v1 and blocks on the conditioned total', async () => {
    const one = (id: string): Automation => ({ rollOptions: [{ id, label: id, roll: 'action', value: 1, cost: { hope: 1 },
      costConditions: [{ markedHp: 1, cost: { hope: 3 } }] }] });
    const blockers: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(one('first'), version);
      c.features.push({ source: 'Class', name: 'Other', text: '', automation: version === 1 ? one('second') : converted(one('second')) });
      c.hope.on = 5;
      c.hp.slots = 6;
      c.hp.on = 1;
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const rows = dialog.querySelectorAll('div.dh-roll-option-row');
      expect(rows).toHaveLength(2);
      for (const row of rows) await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      blockers.push({ rows: rows.map(row => row.text()), disabled: dialog.buttons('Roll to chat')[0].disabled,
        blocked: dialog.text().includes('Not enough Hope'), sent: ui.rolls.length });
    }
    expect(blockers[1]).toEqual(blockers[0]);
    expect(blockers[0]).toMatchObject({ disabled: true, blocked: true, sent: 0 });
  });
});

type EffectDefinition = NonNullable<NonNullable<NonNullable<Automation['actions']>[number]['steps']>[number]['effect']>;

/** The v2 effect automation the converter derives from a v1 effect definition. */
function convertedEffect(effect: EffectDefinition) {
  const source = converted({ actions: [{ id: 'apply', label: 'Apply', steps: [{ op: 'effect', effect }] }] });
  const step = (source as unknown as { rules: { steps: { type: string; effect?: Record<string, unknown> }[] }[] }).rules
    .flatMap(rule => rule.steps).find(item => item.type === 'applyEffect');
  return step!.effect as { automation?: unknown; bindings?: Record<string, unknown> };
}

function activeEffect(effect: EffectDefinition, version: 1 | 2, extra: Record<string, unknown> = {}) {
  const { rollOptions: _options, ...rest } = effect;
  return (version === 1 ? { id: 'effect-1', ...effect, ...extra }
    : { id: 'effect-1', ...rest, ...extra, automation: convertedEffect(effect).automation }) as unknown as ReturnType<typeof emptyCharacter>['effects'][number];
}

async function openDamageDialog(c: ReturnType<typeof emptyCharacter>) {
  const { body } = installFakeDom();
  c.activeWeapons.push({ name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength',
    range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
  expect(syncAutomationState(c)).toBeUndefined();
  const ui = render(c);
  await settle();
  expect(ui.bus.damage?.('Sword', false)).toBe(true);
  await settle();
  return { ui, dialog: body.querySelector('div.dh-rolldlg-backdrop')! };
}

describe('D2 effect options, counters and layout parity', () => {
  it.each([[1, 4], [4, 4], [5, 6], [10, 6]])('matches the counter option value and header at level %i', async (level, max) => {
    const effect: EffectDefinition = { name: 'Surge', kind: 'buff', until: 'scene', counter: { value: 3, max: 4, maxByLevel: { 5: 6 } },
      rollOptions: [{ id: 'damage', label: 'Surge Die', roll: 'damage', effectValue: true, defaultOn: true }] };
    const counters: Automation = { effectCounters: [{ label: 'Surge Die', effect: 'Surge' }, { label: 'Hidden Die', effect: 'Surge', cardOnly: true }],
      actions: [{ id: 'apply', label: 'Apply', steps: [{ op: 'effect', effect }] }] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const c = character(counters, version);
      c.level = level;
      c.effects.push(activeEffect(effect, version, { counter: { value: 3, max: 4, maxByLevel: { 5: 6 } } }));
      const { ui, dialog } = await openDamageDialog(c);
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Surge Die'))!;
      const checkbox = row.querySelector('input[type="checkbox"]')!;
      const preview = dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier'))?.text();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      const outputs = ui.root.querySelectorAll('output').filter(node => node.getAttribute('aria-label') === 'Surge Die').map(node => node.text());
      transcripts.push({ row: row.text(), checked: checkbox.checked, preview, expression: ui.rolls[0].expression,
        contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]), outputs,
        hidden: ui.root.querySelectorAll('output').some(node => node.getAttribute('aria-label') === 'Hidden Die') });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { row: string }).row).toContain('+3');
    expect((transcripts[0] as { outputs: string[] }).outputs).toContain(`3 / d${max}`);
  });

  it('shows Inactive for an effect counter with no active effect', async () => {
    const effect: EffectDefinition = { name: 'Surge', kind: 'buff', counter: { value: 1, max: 4 } };
    const counters: Automation = { effectCounters: [{ label: 'Surge Die', effect: 'Surge' }],
      actions: [{ id: 'apply', label: 'Apply', steps: [{ op: 'effect', effect }] }] };
    const rows: string[][] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(counters, version);
      const ui = render(c);
      await settle();
      rows.push(ui.root.querySelectorAll('output').filter(node => node.getAttribute('aria-label') === 'Surge Die').map(node => node.text()));
    }
    expect(rows[1]).toEqual(rows[0]);
    expect(rows[0].length).toBeGreaterThan(0);
    expect(new Set(rows[0])).toEqual(new Set(['Inactive']));
  });

  it.each([
    { unique: true, target: 'damage' }, { unique: false, target: 'damage' }, { unique: true, target: 'trait' },
  ])('offers only the first matching roll option of a unique effect (unique $unique, $target roll)', async ({ unique, target }) => {
    const effect: EffectDefinition = { name: 'Boon', kind: 'buff', ...(unique ? { unique } : {}),
      rollOptions: [{ id: 'skip', label: 'Skipped', roll: 'attack', value: 9 },
        { id: 'first', label: 'First', roll: 'damage', value: 1 }, { id: 'second', label: 'Second', roll: 'damage', value: 2 },
        { id: 'trait', label: 'Trait', roll: 'action', value: 3 }, { id: 'again', label: 'Again', roll: 'action', value: 4 }] };
    const rows: string[][] = [];
    for (const version of [1, 2] as const) {
      const c = character({}, version);
      c.effects.push(activeEffect(effect, version));
      let dialog;
      if (target === 'damage') ({ dialog } = await openDamageDialog(c));
      else {
        const { body } = installFakeDom();
        expect(syncAutomationState(c)).toBeUndefined();
        const ui = render(c);
        await settle();
        await ui.root.querySelector('div.trait')!.click();
        await settle();
        dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      }
      rows.push(dialog.querySelectorAll('div.dh-roll-option-row').map(node => node.text()));
    }
    expect(rows[1]).toEqual(rows[0]);
    expect(rows[0].some(text => text.includes('First'))).toBe(target === 'damage');
    expect(rows[0].some(text => text.includes('Second'))).toBe(target === 'damage' && !unique);
    expect(rows[0].some(text => text.includes('Again'))).toBe(target === 'trait' ? !unique : false);
  });

  it('keeps class resources out of the action row, and in the header, for classResourceOnly', async () => {
    const auto: Automation = { classResourceOnly: true, resources: [{ id: 'circle', label: 'Circle', initial: 2, max: 3 }],
      actions: [{ id: 'go', label: 'Go', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] };
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(auto, version);
      c.resources = { circle: 2 };
      const ui = render(c);
      await settle();
      const rows = ui.root.querySelectorAll('div.row.actions').filter(node => node.text().includes('Go'));
      transcripts.push({ buttons: ui.root.buttons('Go').length,
        rowHasResource: rows.some(node => node.text().includes('Circle')),
        circleInputs: ui.root.querySelectorAll('input').filter(node => node.getAttribute('aria-label') === 'Circle').length });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect(transcripts[0]).toMatchObject({ buttons: 1, rowHasResource: false });
  });
});
