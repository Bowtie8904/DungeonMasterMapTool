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
import { actionBlocker, actionButtonText, type ChatBenefit } from './engine';
import { rollButtons, type RollButtonHost } from './rollbuttons';
import { v2Claim, v2RunAction, type V2Claim } from './v2-sheet';
import { SheetBus } from './view';

const catalogDirectory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));
const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/g3b2-claims.json', import.meta.url)), 'utf8')) as
  { converted: { file: string; category: Category; id: string; feature?: string; automation: V2Automation }[]; authored: Record<string, V2Automation> };

type Entry = { id: string; name: string; automation?: Record<string, unknown>; features?: { name: string; automation?: Record<string, unknown> }[] };
function entry(file: string, id: string): Entry {
  const found = (JSON.parse(readFileSync(`${catalogDirectory}${file}`, 'utf8')).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}
function convert(category: Category, value: Entry): Entry {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [value] }).entries[0] as unknown as Entry;
}
const rule = (automation: unknown, id: string): Rule => (automation as V2Automation).rules.find(item => item.id === id)!;

/** The maintained entries whose only blocker was chat benefits (G3b2); share-the-burden's transfer belongs to G3c. */
const ROWS: [string, Category, string][] = [['classes.json', 'classes', 'bard-troubadour-specialization'], ['classes.json', 'classes', 'bard-wordsmith-foundation'],
  ['consumables.json', 'consumables', 'hopehold-flare'], ['consumables.json', 'consumables', 'bottled-song'], ['consumables.json', 'consumables', 'ciscan-fog-bottle'],
  ['domain-cards.json', 'domain-cards', 'battle-cry'], ['domain-cards.json', 'domain-cards', 'critical-inspiration'], ['domain-cards.json', 'domain-cards', 'healing-field'],
  ['domain-cards.json', 'domain-cards', 'lean-on-me'], ['domain-cards.json', 'domain-cards', 'lead-by-example'], ['domain-cards.json', 'domain-cards', 'rousing-strike'],
  ['domain-cards.json', 'domain-cards', 'weave-the-flesh'], ['items.json', 'items', 'arcane-prism'], ['items.json', 'items', 'heros-helm'],
  ['weapons.json', 'weapons', 'singing-sword'], ['weapons.json', 'weapons', 'staff-of-augma']];

afterEach(() => vi.unstubAllGlobals());

describe('G3b2 conversion', () => {
  it('converts the chat-benefit entries, and the shared fixture is what the converter produces', () => {
    for (const [file, category, id] of ROWS) {
      const raw = JSON.parse(readFileSync(`${catalogDirectory}${file}`, 'utf8')) as Record<string, unknown>;
      const { legacy } = loadCatalogSources({ ...raw, entries: [entry(file, id)] });
      expect(legacy.map(item => item.diagnostics[0]?.message), id).toEqual([]);
      void category;
    }
    for (const item of fixture.converted) {
      const converted = convert(item.category, entry(item.file, item.id));
      const automation = item.feature ? converted.features!.find(feature => feature.name === item.feature)!.automation : converted.automation;
      expect(automation, item.id).toEqual(item.automation);
    }
    // Share the Burden transfers Stress to the inviting character, which a claim rule cannot (task G3c).
    const raw = JSON.parse(readFileSync(`${catalogDirectory}domain-cards.json`, 'utf8')) as Record<string, unknown>;
    const { legacy } = loadCatalogSources({ ...raw, entries: [entry('domain-cards.json', 'share-the-burden')] });
    expect(legacy[0].fields).toContain('automation.actions[].chatBenefits[].transferStress');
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
      texts: { chatButton: 'Pay up' }, steps: [{ type: 'spend', resource: { track: 'stress' }, amount: 1 },
        { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }, { type: 'report', text: 'Paid.' }] });
  });

  it('rejects what v1 offers elsewhere or keeps apart', () => {
    const reject = (automation: Record<string, unknown>, category: Category = 'domain-cards') => () =>
      convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'x', name: 'X', automation }] });
    // v1 offers an action roll's benefits on the roll's card, not on a report.
    expect(reject({ actions: [{ id: 'use', label: 'Use', actionRoll: { trait: 'spellcast' }, chatBenefits: [{ id: 'b', label: 'B', steps: [] }] }] }))
      .toThrow(/roll's chat card/);
    // D2-b: v1 keeps an effect a benefit applies apart from the same effect the source's own action applies.
    const ward = { name: 'Ward', kind: 'buff' };
    expect(reject({ actions: [{ id: 'use', label: 'Use', steps: [{ op: 'effect', effect: ward }],
      chatBenefits: [{ id: 'b', label: 'B', steps: [{ op: 'effect', effect: ward }] }] }] })).toThrow(/apart/);
    expect(reject({ actions: [{ id: 'use', label: 'Use', allowSourceOwner: true }] })).toThrow(/only beside chatBenefits/);
    expect(reject({ actionBenefits: { 'feat:Rally': [{ id: 'b', label: 'B', steps: [] }] } })).toThrow(/class features/);
    expect(reject({ actions: [{ id: 'use', label: 'Use', chatBenefits: [{ id: 'b', label: 'B', cost: { stress: 1 },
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
    for (const stress of [6, 2]) {
      const c = sheet(2, stress);
      expect(syncAutomationState(c)).toBeUndefined();
      const claim = (await v2Claim(c, {}, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, 'action-use-claim-pay'))!;
      expect(!!claim.blocker, String(stress)).toBe(!!actionBlocker(c, '', {}, { id: v1.id, label: v1.label, cost: v1.cost }));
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
    // The button reads as v1's: the benefit's chat text or label.
    expect(box.buttons().map(button => button.text())).toEqual([actionButtonText(undefined, option.label, { source: 'Hero', label: option.label, actor: 'Hero' }, '')]);
    await box.buttons()[0].click();
    expect(bus.v2Claim).toHaveBeenCalledWith({ id: 41, ts: 410, claims: message.actionBenefits }, 'action-use-claim-battle-cry');
    expect(run).toHaveBeenCalledOnce();
    expect(fetch).not.toHaveBeenCalled();
    expect(message.actionBenefits!.claimedBy).toEqual(['ally-player']);
    expect(box.buttons()).toHaveLength(0);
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
