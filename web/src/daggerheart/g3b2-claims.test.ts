// G3b2: chat claims. v1 `chatBenefits` and `actionBenefits` convert to claim rules that the inviting rule names (`Rule.invite`); the
// inviting run's report carries the invitation, and another character's sheet runs a claim rule of the inviting character's source
// for itself, with a claim the host checks and records (OnlineSessionServerTest runs both paths through the real host).
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildRequestBatch, commitBatch } from '../automation-v2/batch';
import { loadCatalogSources } from '../automation-v2/catalog';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetSources } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, type FakeElement } from '../automation-v2/test-dom';
import type { ActionBenefitOption, ChatMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { actionButtonText } from './engine';
import { rollButtons, type RollButtonHost } from './rollbuttons';
import { v2Claim, v2RunAction, type V2Claim } from './v2-sheet';
import { SheetBus } from './view';
import type { ChatBenefit } from '../automation-v2/v1-types';
import { liveCatalog } from '../catalog-fixtures';

const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/g3b2-claims.json', import.meta.url)), 'utf8')) as
  { converted: { file: string; category: Category; id: string; feature?: string; automation: V2Automation }[]; authored: Record<string, V2Automation>;
    claims: ClaimCase[] };

/**
 * A claim of a maintained entry's benefit (shared with OnlineSessionServerTest): the claim batch the claimant's sheet sends for the
 * converted claim rule (dice show `die`, effect IDs are fixed), which the host test runs beside v1's claim of the same benefit.
 */
interface ClaimCase { name: string; file?: string; id?: string; feature?: string; authored?: string; sourceName?: string; category: Category;
  kind: string; instance: string; caster?: string; option: string; claimant: { hope: number; stress: number; hp: number };
  die?: number; effects?: unknown[]; batch: Record<string, unknown> }

type Entry = { id: string; name: string; automation?: Record<string, unknown>; features?: { name: string; automation?: Record<string, unknown> }[] };
function entry(file: string, id: string): Entry {
  const found = (liveCatalog(file).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}
function convert(category: Category, value: Entry): Entry {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [value] }).entries[0] as unknown as Entry;
}
const rule = (automation: unknown, id: string): Rule => (automation as V2Automation).rules.find(item => item.id === id)!;

/** The maintained entries whose only blocker was chat benefits (G3b2); share-the-burden's transfer is G3c's. */
const ROWS: [string, Category, string][] = [['classes.json', 'classes', 'bard-troubadour-specialization'], ['classes.json', 'classes', 'bard-wordsmith-foundation'],
  ['consumables.json', 'consumables', 'hopehold-flare'], ['consumables.json', 'consumables', 'bottled-song'], ['consumables.json', 'consumables', 'ciscan-fog-bottle'],
  ['domain-cards.json', 'domain-cards', 'battle-cry'], ['domain-cards.json', 'domain-cards', 'critical-inspiration'], ['domain-cards.json', 'domain-cards', 'healing-field'],
  ['domain-cards.json', 'domain-cards', 'lean-on-me'], ['domain-cards.json', 'domain-cards', 'lead-by-example'], ['domain-cards.json', 'domain-cards', 'rousing-strike'],
  ['domain-cards.json', 'domain-cards', 'weave-the-flesh'], ['items.json', 'items', 'arcane-prism'], ['items.json', 'items', 'heros-helm'],
  ['weapons.json', 'weapons', 'singing-sword'], ['weapons.json', 'weapons', 'staff-of-augma'], ['domain-cards.json', 'domain-cards', 'bloodbath'],
  ['domain-cards.json', 'domain-cards', 'sanguine-feast']];

afterEach(() => vi.unstubAllGlobals());

describe('G3b2 conversion', () => {
  it('converts the chat-benefit entries, and the shared fixture is what the converter produces', () => {
    for (const [file, category, id] of ROWS) {
      const raw = liveCatalog(file) as Record<string, unknown>;
      const { legacy } = loadCatalogSources({ ...raw, entries: [entry(file, id)] });
      expect(legacy.map(item => item.diagnostics[0]?.message), id).toEqual([]);
      void category;
    }
    for (const item of fixture.converted) {
      const converted = convert(item.category, entry(item.file, item.id));
      const automation = item.feature ? converted.features!.find(feature => feature.name === item.feature)!.automation : converted.automation;
      expect(automation, item.id).toEqual(item.automation);
    }
    // Share the Burden's Stress transfer to the inviting character is G3c's (g3c-transfer.test.ts).
  });

  it('turns each benefit into a claim rule the inviting rule names, with v1\'s claim limits as trigger and invitation fields', () => {
    const helm = convert('items', entry('items.json', 'heros-helm'));
    expect(rule(helm.automation, 'trigger-helm').invite).toEqual({ rules: ['trigger-helm-claim-hope'], allowSourceOwner: true });
    const staff = convert('weapons', entry('weapons.json', 'staff-of-augma'));
    const catalytic = rule(staff.automation, 'trigger-catalytic-claim-catalytic');
    expect(catalytic.trigger).toEqual({ type: 'claim', exclusive: true });
    // v1's host applies a claimed effect with host stacking; its single-use bonus is G3a's prepared option.
    expect(catalytic.steps).toEqual([expect.objectContaining({ type: 'applyEffect', effect: expect.objectContaining({ key: 'Catalytic', stacking: 'replaceSource',
      automation: { rules: [expect.objectContaining({ id: 'prepared-0' })] } }) })]);
    const converted = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X',
      automation: { actions: [{ id: 'use', label: 'Use', chatBenefitLimit: 2, excludeSourceActor: true, chatBenefits: [
        { id: 'pay', label: 'Pay', cost: { stress: 1 }, sourceOnly: true, texts: { chatButton: 'Pay up' }, report: { text: 'Paid.' },
          steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] }] } }] }).entries[0].automation;
    expect(rule(converted, 'action-use').invite).toEqual({ rules: ['action-use-claim-pay'], maxClaims: 2, excludeSourceActor: true });
    expect(rule(converted, 'action-use-claim-pay')).toEqual({ id: 'action-use-claim-pay', label: 'Pay', trigger: { type: 'claim', sourceOnly: true },
      // Task TX3a: the claim report's title, its label as shown before it was required.
      texts: { chatButton: 'Pay up', reportTitle: 'Pay' }, steps: [{ type: 'spend', resource: { track: 'stress' }, amount: 1 },
        { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }, { type: 'report', text: 'Paid.' }] });
  });

  it('rejects what v1 offers elsewhere or keeps apart', () => {
    const reject = (automation: Record<string, unknown>, category: Category = 'domain-cards') => () =>
      convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'x', name: 'X', automation }] });
    // v1 offers an action roll's benefits on the roll's card; v2 invites from the run's report, which follows the roll.
    const rolled = reject({ actions: [{ id: 'use', label: 'Use', actionRoll: { trait: 'spellcast' }, chatBenefits: [{ id: 'b', label: 'B', steps: [] }] }] })();
    expect(rule(rolled.entries[0].automation, 'action-use')).toMatchObject({ invite: { rules: ['action-use-claim-b'] },
      steps: [expect.objectContaining({ type: 'requestRoll' })] });
    // A paid claim that clears HP first clears it and refuses the claim when nothing was cleared, before it pays (v1's check).
    const paid = reject({ actions: [{ id: 'use', label: 'Use', chatBenefits: [{ id: 'b', label: 'B', cost: { stress: 1 },
      steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] }] })();
    expect(rule(paid.entries[0].automation, 'action-use-claim-b').steps).toEqual([
      { type: 'change', operation: 'clear', resource: { track: 'hp' }, amount: 1, as: 'claimedHp' },
      { type: 'require', when: { expr: 'results.claimedHp > 0' }, unavailable: 'There is no recoverable HP to clear. No Stress was marked.' },
      { type: 'spend', resource: { track: 'stress' }, amount: 1 }]);
    // D2-b (G3x): an effect a benefit and the source's own action both apply converts; a claim's effect is per inviting character.
    const ward = { name: 'Ward', kind: 'buff' };
    expect(reject({ actions: [{ id: 'use', label: 'Use', steps: [{ op: 'effect', effect: ward }],
      chatBenefits: [{ id: 'b', label: 'B', steps: [{ op: 'effect', effect: ward }] }] }] })).not.toThrow();
    expect(reject({ actions: [{ id: 'use', label: 'Use', allowSourceOwner: true }] })).toThrow(/only beside chatBenefits/);
    expect(reject({ actionBenefits: { 'feat:Rally': [{ id: 'b', label: 'B', steps: [] }] } })).toThrow(/class features/);
    expect(reject({ actions: [{ id: 'use', label: 'Use', chatBenefits: [{ id: 'b', label: 'B', cost: { hp: 1 },
      steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] }] })).toThrow(/no HP can be recovered/);
    expect(reject({ actions: [{ id: 'use', label: 'Use', chatBenefits: [{ id: 'b', label: 'B', steps: [{ op: 'gain', resource: 'favor', amount: 1 }] }] }] }))
      .toThrow(/core tracks/);
  });
});

function sheet(hope: number, stress: number): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = hope; c.hope.slots = 6; c.stress.on = stress; c.stress.slots = 6;
  return c;
}

/** The report the host builds for an invitation (attachInvite), with the claim rules of the source. */
function hostReport(source: string, name: string, kind: string, category: Category, automation: V2Automation, ids: string[]): ChatMessage {
  const rules = automation.rules.filter(item => ids.includes(item.id));
  const options: ActionBenefitOption[] = rules.map(item => ({ id: item.id, label: item.label!, steps: [], source, rule: item.id,
    ...item.texts && { texts: item.texts }, ...item.trigger.type === 'claim' && item.trigger.exclusive && { exclusiveClaim: true },
    ...item.trigger.type === 'claim' && item.trigger.sourceOnly && { sourceOnly: true } }));
  return { id: 41, ts: 410, fromId: 'caster-player', from: 'Caster', actorId: 'caster', text: `ACTION USED\n${name}\nCaster`,
    actionBenefits: { sessionId: 'session', actorIds: ['ally'], claimedBy: [], options,
      sources: { [source]: { name, kind, category, automation: { rules } } } } };
}

describe('G3b2 invitations and claims on the sheet', () => {
  it('names the inviting rule on its report, and the batch carries it to the host', async () => {
    installFakeDom();
    const card = fixture.converted.find(item => item.id === 'battle-cry')!;
    const c = sheet(2, 3);
    c.loadout = [{ name: 'Battle Cry', domain: 'Valor', level: 1, type: 'Ability', recall: 0, text: '', automation: card.automation } as unknown as CharacterSheet['loadout'][number]];
    expect(syncAutomationState(c)).toBeUndefined();
    const key = sheetSources(c).sources[0].key;
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    expect(await v2RunAction(c, { commit, commitReports: true }, { sourceKey: key, ruleId: 'action-use', changed: 'Battle Cry', rowLabel: 'Battle Cry' })).toBe('');
    const request = commit.mock.calls[0][0];
    // v1's host reports an action that offers benefits without other lines as "Used <label>.".
    expect(request.reports).toEqual([expect.objectContaining({ lines: ['Used Battle Cry.'], invite: { rule: 'action-use', source: key } })]);
    expect(buildRequestBatch(request, { self: 'caster' }).reports).toEqual([expect.objectContaining({ invite: { rule: 'action-use', source: key } })]);
  });

  it('runs the claim rule for the claimant, as v1\'s host applies the benefit, and sends the claim with the commit', async () => {
    installFakeDom();
    const card = fixture.converted.find(item => item.id === 'battle-cry')!;
    const message = hostReport('cry-v2', 'Battle Cry', 'card', 'domain-cards', card.automation, ['action-use-claim-battle-cry']);
    const c = sheet(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const claim = (await v2Claim(c, { commit, commitReports: true }, { id: message.id, ts: message.ts, claims: message.actionBenefits! },
      'action-use-claim-battle-cry'))!;
    expect(claim.blocker).toBeUndefined();
    expect(await claim.run()).toEqual({ claimed: true });
    const request = commit.mock.calls[0][0];
    expect(request.claim).toEqual({ message: { id: 41, ts: 410 }, benefit: 'action-use-claim-battle-cry' });
    // v1: clear 1 Stress and gain 1 Hope on the claimant's sheet, titled by the benefit's label.
    expect(request.runs[0].result.operations).toEqual([
      expect.objectContaining({ type: 'change', operation: 'clear', before: 3, after: 2 }),
      expect.objectContaining({ type: 'change', operation: 'gain', before: 2, after: 3 })]);
    expect(request.reports![0].title).toBe('If you can hear the cry: clear 1 Stress and gain 1 Hope');
    const batch = buildRequestBatch(request, { self: 'ally' });
    expect(batch).toMatchObject({ actorId: 'ally', source: { key: 'cry-v2', name: 'Battle Cry' }, rule: 'action-use-claim-battle-cry',
      sources: { 'cry-v2': { expected: null, kind: 'card', name: 'Battle Cry' } }, claim: request.claim });
    // A claim reaches the host even when it changes nothing, so the host can refuse it as v1 does.
    const transport = vi.fn(async () => new Response(JSON.stringify({ ok: true }), { status: 200 }));
    await commitBatch({ ...batch, operations: [] }, transport);
    expect(transport).toHaveBeenCalledOnce();
  });

  it('disables a paid claim the claimant cannot pay, as v1\'s button does', async () => {
    installFakeDom();
    const v1: ChatBenefit = { id: 'pay', label: 'Pay', cost: { stress: 1 }, steps: [{ op: 'gain', resource: 'hope', amount: 1 }] };
    const automation = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X',
      automation: { actions: [{ id: 'use', label: 'Use', chatBenefits: [v1] }] } }] }).entries[0].automation as V2Automation;
    const message = hostReport('x1', 'X', 'card', 'domain-cards', automation, ['action-use-claim-pay']);
    // v1's button was disabled with every Stress marked and enabled with free Stress (v1 retired, task M2).
    for (const [stress, blocked] of [[6, true], [2, false]] as const) {
      const c = sheet(2, stress);
      expect(syncAutomationState(c)).toBeUndefined();
      const claim = (await v2Claim(c, {}, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, 'action-use-claim-pay'))!;
      expect(!!claim.blocker, String(stress)).toBe(blocked);
    }
  });

  it('applies a claimed effect with host stacking from the inviting source', async () => {
    installFakeDom();
    const staff = convert('weapons', entry('weapons.json', 'staff-of-augma'));
    const message = hostReport('staff-1', 'Staff of Augma', 'weapon', 'weapons', staff.automation as unknown as V2Automation, ['trigger-catalytic-claim-catalytic']);
    const c = sheet(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const claim = (await v2Claim(c, { commit }, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, 'trigger-catalytic-claim-catalytic'))!;
    expect(await claim.run()).toEqual({ claimed: true });
    expect(commit.mock.calls[0][0].runs[0].result.operations).toEqual([expect.objectContaining({ type: 'applyEffect', holder: 'self', source: 'staff-1',
      effect: expect.objectContaining({ key: 'Catalytic', stacking: 'replaceSource' }) })]);
  });
});

describe('G3b2 chat buttons', () => {
  function host(claim: V2Claim): { host: RollButtonHost; bus: SheetBus } {
    const bus = new SheetBus();
    bus.v2Claim = vi.fn(async () => claim);
    return { bus, host: { actorIds: () => ['ally'], sheet: async () => ({ character: sheet(2, 3), bus,
      save: Object.assign(() => undefined, { flush: async () => undefined }) }), send: () => true, log: () => undefined, toast: vi.fn(),
    playerId: 'ally-player', supportsPartyFeatures: () => true, sessionId: () => 'session' } };
  }

  it('runs a v2 option through the claimant\'s sheet instead of v1\'s claim request', async () => {
    installFakeDom();
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    const card = fixture.converted.find(item => item.id === 'battle-cry')!;
    const message = hostReport('cry-v2', 'Battle Cry', 'card', 'domain-cards', card.automation, ['action-use-claim-battle-cry']);
    const run = vi.fn(async () => ({ claimed: true }));
    const { host: claimHost, bus } = host({ run });
    const box = rollButtons(message, claimHost) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const option = message.actionBenefits!.options[0];
    // The button reads as v1's: the benefit's chat text (task TX3a: the label, filled as texts.chatButton).
    expect(box.buttons().map(button => button.text())).toEqual([actionButtonText(option.texts!.chatButton!, { source: 'Hero', label: option.label, actor: 'Hero' }, '')]);
    await box.buttons()[0].click();
    expect(bus.v2Claim).toHaveBeenCalledWith({ id: 41, ts: 410, claims: message.actionBenefits }, 'action-use-claim-battle-cry');
    expect(run).toHaveBeenCalledOnce();
    expect(fetch).not.toHaveBeenCalled();
    expect(message.actionBenefits!.claimedBy).toEqual(['ally-player']);
    expect(box.buttons()).toHaveLength(0);
  });

  it('shows the inviting source on hover of a v2 claim button, like v1', async () => {
    installFakeDom();
    const card = fixture.converted.find(item => item.id === 'battle-cry')!;
    const message = { ...hostReport('cry-hover', 'Battle Cry', 'card', 'domain-cards', card.automation, ['action-use-claim-battle-cry']),
      rollSource: { name: 'Battle Cry', text: 'Roll a d6 and rally your allies.', source: 'Valor - Level 1 Ability' } };
    const { host: claimHost } = host({ run: vi.fn(async () => ({ claimed: true })) });
    const box = rollButtons(message, claimHost) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const anchor = box.querySelectorAll('div').find(node => node.className.includes('action-source-anchor'))!;
    const preview = anchor.querySelectorAll('div').find(node => node.className.includes('roll-source-preview'))!;
    expect(anchor.buttons()).toHaveLength(1);
    expect(preview.text()).toContain('Battle Cry');
    expect(preview.text()).toContain('rally your allies');
  });

  it('names the inviting source, with its text, in the claim\'s own report', async () => {
    installFakeDom();
    const card = fixture.converted.find(item => item.id === 'battle-cry')!;
    const message = hostReport('cry-report', 'Battle Cry', 'card', 'domain-cards', card.automation, ['action-use-claim-battle-cry']);
    const c = sheet(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const rollSource = { name: 'Battle Cry', text: 'Rally your allies.', source: 'Valor - Level 1 Ability' };
    const claim = (await v2Claim(c, { commit, commitReports: true }, { id: message.id, ts: message.ts, claims: message.actionBenefits!, rollSource },
      'action-use-claim-battle-cry'))!;
    await claim.run();
    expect(commit.mock.calls[0][0].reports![0].rollSource).toMatchObject({ text: 'Rally your allies.', source: 'Valor - Level 1 Ability' });
  });

  it('keeps the claim open and shows why when it was not applied, and shows a blocked claim disabled', async () => {
    installFakeDom();
    const card = fixture.converted.find(item => item.id === 'battle-cry')!;
    const message = hostReport('cry-v2', 'Battle Cry', 'card', 'domain-cards', card.automation, ['action-use-claim-battle-cry']);
    const { host: refused } = host({ run: async () => ({ claimed: false, message: 'Nothing to clear' }) });
    const box = rollButtons(message, refused) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    await box.buttons()[0].click();
    expect(refused.toast).toHaveBeenCalledWith('Nothing to clear');
    expect(message.actionBenefits!.claimedBy).toEqual([]);
    expect(box.buttons()[0].disabled).toBe(false);
    const { host: blocked } = host({ blocker: 'Not enough Stress', run: async () => ({ claimed: false }) });
    const other = rollButtons(message, blocked) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(other.buttons()[0].disabled).toBe(true);
    expect(other.buttons()[0].title).toBe('Not enough Stress');
  });
});

/** The claim batch the claimant's sheet sends for a fixture case, through v2Claim and the host batch builder. */
async function claimBatch(item: ClaimCase): Promise<Record<string, unknown>> {
  installFakeDom();
  let name: string;
  let automation: V2Automation;
  if (item.authored) {
    name = item.sourceName!;
    automation = fixture.authored[item.authored];
  } else {
    const converted = convert(item.category, entry(item.file!, item.id!));
    const feature = item.feature ? converted.features!.find(candidate => candidate.name === item.feature)! : undefined;
    name = feature?.name ?? converted.name;
    automation = (feature ?? converted).automation as unknown as V2Automation;
  }
  // The host keys a report's source by the inviting character and its instance key.
  const key = `claim:${item.caster ?? 'caster'}:${item.instance}`;
  const message = hostReport(key, name, item.kind, item.category, automation, [item.option]);
  const c = sheet(item.claimant.hope, item.claimant.stress);
  c.hp.on = item.claimant.hp; c.hp.slots = 6;
  if (item.effects) c.effects = structuredClone(item.effects) as CharacterSheet['effects'];
  expect(syncAutomationState(c)).toBeUndefined();
  let ids = 0;
  const random = vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(<T extends ArrayBufferView>(buffer: T) => {
    (buffer as unknown as Uint32Array)[0] = (item.die ?? 1) - 1;
    return buffer;
  });
  // Effect and request IDs are fixed, so the host test can refer to them.
  const uuid = vi.spyOn(globalThis.crypto, 'randomUUID').mockImplementation(() => `claim-${item.name}-${ids++}` as `${string}-${string}-${string}-${string}-${string}`);
  try {
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const claim = (await v2Claim(c, { commit, commitReports: true }, { id: 41, ts: 410, claims: message.actionBenefits! }, item.option))!;
    expect(await claim.run(), item.name).toEqual({ claimed: true });
    return JSON.parse(JSON.stringify(buildRequestBatch(commit.mock.calls[0][0], { self: 'ally' }))) as Record<string, unknown>;
  } finally {
    random.mockRestore();
    uuid.mockRestore();
  }
}

describe('G3b2 claim batches shared with the host test', () => {
  it('are what the claimant\'s sheet sends for the converted claim rule', async () => {
    expect(fixture.claims.map(item => item.name)).toEqual(expect.arrayContaining(['rousing-strike', 'healing-field', 'bottled-song']));
    for (const item of fixture.claims) expect(await claimBatch(item), item.name).toEqual(item.batch);
  });
});
