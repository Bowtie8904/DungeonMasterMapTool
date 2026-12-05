// Chat claims: claim rules that the inviting rule names (`Rule.invite`); the inviting run's report carries the invitation, and another
// character's sheet runs a claim rule of the inviting character's source for itself, with a claim the host checks and records
// (OnlineServerFeatureClaimsTest runs claims of the same test entries through the real host). Everything here runs on test catalog
// entries and hand-written sources.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildRequestBatch, commitBatch } from './automation/batch';
import { sheetSources } from './automation/dispatch';
import type { Automation as V2Automation, Category, Rule } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import type { ActionBenefitOption, ChatMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { actionButtonText } from './engine';
import { rollButtons, type RollButtonHost } from './rollbuttons';
import type { ClaimButton } from './sheet/sheet-bus';
import { SheetBus } from './view';
import { testEntry } from '../test-support/test-catalogs';
import { claimButton, runSourceAction } from './sheet/sheet-actions';
import { sharedText } from './text-catalog';

type Card = { name: string; domain: string; level: number; cardType: string; text: string; automation: V2Automation };
type Feature = { name: string; text: string; automation: V2Automation };
/** A test card whose action invites two claims: fixed changes (clear a Stress, gain a Hope) and a rolled amount (clear d4 Stress). */
const RELIEF = () => testEntry<Card>('domain-cards', 'test-rolled-relief-card');
const RELIEF_CLAIM = 'action-use-claim-relief';
const ROLLED_CLAIM = 'action-use-claim-rolled';
/** A test class feature whose action invites a claim (clear a Hit Point): a claim of a feature. */
const SONG = () => testEntry<{ features: Feature[] }>('classes', 'test-claim-song-class').features[0];
const SONG_CLAIM = 'action-use-claim-heal';
const rule = (automation: unknown, id: string): Rule => (automation as V2Automation).rules.find(item => item.id === id)!;
/** The relief card's source line, as the host shows it on hover. */
const reliefSource = (card: Card) => `${card.domain} - Level ${card.level} ${card.cardType}`;

/** A test weapon whose after-roll rule invites an exclusive claim that applies a buff with host stacking. */
const BUFF_WEAPON = () => testEntry<{ name: string; automation: V2Automation }>('weapons', 'test-claimed-buff-weapon');
const BUFF_CLAIM = 'trigger-boost-claim';

afterEach(() => vi.unstubAllGlobals());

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

describe('invitations and claims on the sheet', () => {
  it('names the inviting rule on its report, and the batch carries it to the host', async () => {
    installFakeDom();
    const card = RELIEF();
    const c = sheet(2, 3);
    c.loadout = [{ name: card.name, domain: card.domain, level: card.level, type: card.cardType, recall: 0, text: card.text,
      automation: card.automation } as unknown as CharacterSheet['loadout'][number]];
    expect(syncAutomationState(c)).toBeUndefined();
    const key = sheetSources(c).sources[0].key;
    const commit = vi.fn(async (_request: CommitRequest) => true);
    expect(await runSourceAction(c, { commit, commitReports: true }, { sourceKey: key, ruleId: 'action-use', changed: card.name, rowLabel: card.name })).toBe('');
    const request = commit.mock.calls[0][0];
    // An action that offers benefits without other lines reports "Used <label>.".
    expect(request.reports).toEqual([expect.objectContaining({ lines: [sharedText('report.usedLabel', { label: rule(card.automation, 'action-use').label! })],
      invite: { rule: 'action-use', source: key } })]);
    expect(buildRequestBatch(request, { self: 'caster' }).reports).toEqual([expect.objectContaining({ invite: { rule: 'action-use', source: key } })]);
  });

  it('runs the claim rule for the claimant and sends the claim with the commit', async () => {
    installFakeDom();
    const card = RELIEF();
    const message = hostReport('relief-v2', card.name, 'card', 'domain-cards', card.automation, [RELIEF_CLAIM]);
    const c = sheet(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const claim = (await claimButton(c, { commit, commitReports: true }, { id: message.id, ts: message.ts, claims: message.actionBenefits! },
      RELIEF_CLAIM))!;
    expect(claim.blocker).toBeUndefined();
    expect(await claim.run()).toEqual({ claimed: true });
    const request = commit.mock.calls[0][0];
    expect(request.claim).toEqual({ message: { id: 41, ts: 410 }, benefit: RELIEF_CLAIM });
    // Clear 1 Stress and gain 1 Hope on the claimant's sheet, titled by the benefit's label.
    expect(request.runs[0].result.operations).toEqual([
      expect.objectContaining({ type: 'change', operation: 'clear', before: 3, after: 2 }),
      expect.objectContaining({ type: 'change', operation: 'gain', before: 2, after: 3 })]);
    expect(request.reports![0].title).toBe(rule(card.automation, RELIEF_CLAIM).label);
    const batch = buildRequestBatch(request, { self: 'ally' });
    expect(batch).toMatchObject({ actorId: 'ally', source: { key: 'relief-v2', name: card.name }, rule: RELIEF_CLAIM,
      sources: { 'relief-v2': { expected: null, kind: 'card', name: card.name } }, claim: request.claim });
    // A claim reaches the host even when it changes nothing, so the host can refuse it.
    const transport = vi.fn(async () => new Response(JSON.stringify({ ok: true }), { status: 200 }));
    await commitBatch({ ...batch, operations: [] }, transport);
    expect(transport).toHaveBeenCalledOnce();
  });

  it('disables a paid claim the claimant cannot pay', async () => {
    installFakeDom();
    // The card "X": its action "Use" invites the claim "Pay" (mark 1 Stress to gain 1 Hope).
    const automation = { rules: [
      { id: 'action-use', label: 'Use', trigger: { type: 'action' }, steps: [], invite: { rules: ['action-use-claim-pay'] },
        texts: { button: 'Use', reportTitle: 'X - Use' } },
      { id: 'action-use-claim-pay', label: 'Pay', trigger: { type: 'claim' }, steps: [{ type: 'spend', resource: { track: 'stress' }, amount: 1 },
        { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }], texts: { chatButton: 'Pay', reportTitle: 'Pay' } },
    ] } as unknown as V2Automation;
    const message = hostReport('x1', 'X', 'card', 'domain-cards', automation, ['action-use-claim-pay']);
    // The button is disabled with every Stress marked and enabled with free Stress.
    for (const [stress, blocked] of [[6, true], [2, false]] as const) {
      const c = sheet(2, stress);
      expect(syncAutomationState(c)).toBeUndefined();
      const claim = (await claimButton(c, {}, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, 'action-use-claim-pay'))!;
      expect(!!claim.blocker, String(stress)).toBe(blocked);
    }
  });

  it('applies a claimed effect with host stacking from the inviting source', async () => {
    installFakeDom();
    const weapon = BUFF_WEAPON();
    const message = hostReport('staff-1', weapon.name, 'weapon', 'weapons', weapon.automation, [BUFF_CLAIM]);
    const c = sheet(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const claim = (await claimButton(c, { commit }, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, BUFF_CLAIM))!;
    expect(await claim.run()).toEqual({ claimed: true });
    const step = rule(weapon.automation, BUFF_CLAIM).steps[0] as Extract<V2Automation['rules'][number]['steps'][number], { type: 'applyEffect' }>;
    expect(commit.mock.calls[0][0].runs[0].result.operations).toEqual([expect.objectContaining({ type: 'applyEffect', holder: 'self', source: 'staff-1',
      effect: expect.objectContaining({ key: step.effect.key, stacking: 'replaceSource' }) })]);
  });
});

describe('claim chat buttons', () => {
  function host(claim: ClaimButton): { host: RollButtonHost; bus: SheetBus } {
    const bus = new SheetBus();
    bus.chatClaim = vi.fn(async () => claim);
    return { bus, host: { actorIds: () => ['ally'], sheet: async () => ({ character: sheet(2, 3), bus,
      save: Object.assign(() => undefined, { flush: async () => undefined }) }), send: () => true, log: () => undefined, toast: vi.fn(),
    playerId: 'ally-player', sessionId: () => 'session' } };
  }

  it('runs a v2 option through the claimant\'s sheet', async () => {
    installFakeDom();
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    const card = RELIEF();
    const message = hostReport('relief-v2', card.name, 'card', 'domain-cards', card.automation, [RELIEF_CLAIM]);
    const run = vi.fn(async () => ({ claimed: true }));
    const { host: claimHost, bus } = host({ run });
    const box = rollButtons(message, claimHost) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const option = message.actionBenefits!.options[0];
    // The button reads the benefit's chat text (its label, filled as texts.chatButton).
    expect(box.buttons().map(button => button.text())).toEqual([actionButtonText(option.texts!.chatButton!, { source: 'Hero', label: option.label, actor: 'Hero' }, '')]);
    await box.buttons()[0].click();
    expect(bus.chatClaim).toHaveBeenCalledWith({ id: 41, ts: 410, claims: message.actionBenefits }, RELIEF_CLAIM);
    expect(run).toHaveBeenCalledOnce();
    expect(fetch).not.toHaveBeenCalled();
    expect(message.actionBenefits!.claimedBy).toEqual(['ally-player']);
    expect(box.buttons()).toHaveLength(0);
  });

  it('shows the inviting source on hover of a v2 claim button', async () => {
    installFakeDom();
    const card = RELIEF();
    const message = { ...hostReport('relief-hover', card.name, 'card', 'domain-cards', card.automation, [RELIEF_CLAIM]),
      rollSource: { name: card.name, text: card.text, source: reliefSource(card) } };
    const { host: claimHost } = host({ run: vi.fn(async () => ({ claimed: true })) });
    const box = rollButtons(message, claimHost) as unknown as FakeElement;
    await new Promise(resolve => setTimeout(resolve, 0));
    const anchor = box.querySelectorAll('div').find(node => node.className.includes('action-source-anchor'))!;
    const preview = anchor.querySelectorAll('div').find(node => node.className.includes('roll-source-preview'))!;
    expect(anchor.buttons()).toHaveLength(1);
    expect(preview.text()).toContain(card.name);
    expect(preview.text()).toContain(card.text);
  });

  it('names the inviting source, with its text, in the claim\'s own report', async () => {
    installFakeDom();
    const card = RELIEF();
    const message = hostReport('relief-report', card.name, 'card', 'domain-cards', card.automation, [RELIEF_CLAIM]);
    const c = sheet(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const rollSource = { name: card.name, text: card.text, source: reliefSource(card) };
    const claim = (await claimButton(c, { commit, commitReports: true }, { id: message.id, ts: message.ts, claims: message.actionBenefits!, rollSource },
      RELIEF_CLAIM))!;
    await claim.run();
    expect(commit.mock.calls[0][0].reports![0].rollSource).toMatchObject({ text: card.text, source: reliefSource(card) });
  });

  it('keeps the claim open and shows why when it was not applied, and shows a blocked claim disabled', async () => {
    installFakeDom();
    const card = RELIEF();
    const message = hostReport('relief-v2', card.name, 'card', 'domain-cards', card.automation, [RELIEF_CLAIM]);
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

/** A claim of a source's benefit: the claimant's start (with its effects) and the die the claim rolls. */
interface ClaimCase { name: string; sourceName: string; automation: V2Automation; kind: string; category: Category; instance: string;
  caster?: string; option: string; claimant: { hope: number; stress: number; hp: number }; die?: number; effects?: unknown[] }

/** The claim batch the claimant's sheet sends for a case, through claimButton and the host batch builder. */
async function claimBatch(item: ClaimCase): Promise<Record<string, unknown>> {
  installFakeDom();
  // The host keys a report's source by the inviting character and its instance key.
  const key = `claim:${item.caster ?? 'caster'}:${item.instance}`;
  const message = hostReport(key, item.sourceName, item.kind, item.category, item.automation, [item.option]);
  const c = sheet(item.claimant.hope, item.claimant.stress);
  c.hp.on = item.claimant.hp; c.hp.slots = 6;
  if (item.effects) c.effects = structuredClone(item.effects) as CharacterSheet['effects'];
  expect(syncAutomationState(c)).toBeUndefined();
  let ids = 0;
  const random = vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(<T extends ArrayBufferView>(buffer: T) => {
    (buffer as unknown as Uint32Array)[0] = (item.die ?? 1) - 1;
    return buffer;
  });
  // Effect and request IDs are fixed, so a later case can refer to them.
  const uuid = vi.spyOn(globalThis.crypto, 'randomUUID').mockImplementation(() => `claim-${item.name}-${ids++}` as `${string}-${string}-${string}-${string}-${string}`);
  try {
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const claim = (await claimButton(c, { commit, commitReports: true }, { id: 41, ts: 410, claims: message.actionBenefits! }, item.option))!;
    expect(await claim.run(), item.name).toEqual({ claimed: true });
    return JSON.parse(JSON.stringify(buildRequestBatch(commit.mock.calls[0][0], { self: 'ally' }))) as Record<string, unknown>;
  } finally {
    random.mockRestore();
    uuid.mockRestore();
  }
}

describe('claim batches the claimant\'s sheet sends to the host', () => {
  const card = RELIEF();
  const relief = { sourceName: card.name, automation: card.automation, kind: 'card', category: 'domain-cards' as Category, instance: 'relief-v2' };
  const claimant = { hope: 2, stress: 3, hp: 3 };
  const change = (track: string, operation: string, requested: number, before: number, after: number) => ({ type: 'change',
    resource: { resource: { actor: 'ally', track } }, operation, requested, amount: Math.abs(after - before), before, after });

  it('carry the source, the claim and the claim rule\'s fixed changes', async () => {
    const batch = await claimBatch({ name: 'relief', ...relief, option: RELIEF_CLAIM, claimant });
    expect(batch).toMatchObject({ version: 1, actorId: 'ally', source: { key: 'claim:caster:relief-v2', name: card.name }, rule: RELIEF_CLAIM,
      sources: { 'claim:caster:relief-v2': { expected: null, kind: 'card', name: card.name } }, label: rule(card.automation, RELIEF_CLAIM).label,
      claim: { message: { id: 41, ts: 410 }, benefit: RELIEF_CLAIM }, requestId: 'claim-relief-0' });
    expect(batch.operations).toEqual([change('stress', 'clear', 1, 3, 2), change('hope', 'gain', 1, 2, 3)]);
  });

  it('carry changes of nothing on full tracks, so the host can refuse or record the claim', async () => {
    const batch = await claimBatch({ name: 'relief-full', ...relief, option: RELIEF_CLAIM, claimant: { hope: 6, stress: 0, hp: 3 } });
    expect(batch.operations).toEqual([change('stress', 'clear', 1, 0, 0), change('hope', 'gain', 1, 6, 6)]);
  });

  it('carry the claim\'s own roll and the amount it rolled', async () => {
    const batch = await claimBatch({ name: 'rolled', ...relief, option: ROLLED_CLAIM, claimant: { hope: 2, stress: 5, hp: 3 }, die: 3 });
    const operations = batch.operations as Array<Record<string, unknown>>;
    expect(operations).toHaveLength(2);
    expect(operations[0]).toMatchObject({ type: 'roll', roll: { roll: { total: 3, dice: [{ face: 3, sides: 4, source: card.name }] } } });
    expect(operations[1]).toEqual(change('stress', 'clear', 3, 5, 2));
  });

  it('name the feature as the source of a feature\'s claim', async () => {
    const song = SONG();
    const batch = await claimBatch({ name: 'song', sourceName: song.name, automation: song.automation, kind: 'feature', category: 'classes',
      instance: 'song-1', caster: 'bard', option: SONG_CLAIM, claimant });
    expect(batch).toMatchObject({ source: { key: 'claim:bard:song-1', name: song.name },
      sources: { 'claim:bard:song-1': { expected: null, kind: 'feature', name: song.name } }, rule: SONG_CLAIM });
    expect(batch.operations).toEqual([change('hp', 'clear', 1, 3, 2)]);
  });

  it('replace an effect claimed earlier from the same source only', async () => {
    const weapon = BUFF_WEAPON();
    const effect = (rule(weapon.automation, BUFF_CLAIM).steps[0] as unknown as { effect: { key: string } }).effect;
    const boost = { sourceName: weapon.name, automation: weapon.automation, kind: 'weapon', category: 'weapons' as Category, instance: 'weapon-20',
      option: BUFF_CLAIM, claimant };
    const held = (id: string) => [{ ...effect, id, until: 'manual', source: weapon.name, sourceActorId: 'caster', sourceKey: 'claim:caster:weapon-20',
      params: {} }];
    const first = await claimBatch({ name: 'boost', ...boost });
    expect(first.operations).toEqual([{ type: 'applyEffect', holder: 'ally', id: 'claim-boost-2', source: 'claim:caster:weapon-20', effect, params: {} }]);
    const again = await claimBatch({ name: 'boost-again', ...boost, effects: held('claim-boost-2') });
    expect(again.operations).toEqual([
      { type: 'removeEffect', holder: 'ally', id: 'claim-boost-2', key: effect.key, reason: 'replaced' },
      { type: 'applyEffect', holder: 'ally', id: 'claim-boost-again-2', source: 'claim:caster:weapon-20', effect, params: {} }]);
    // Another character's claim of the same weapon is another source: the effect from the first stays.
    const other = await claimBatch({ name: 'boost-other', ...boost, caster: 'other', effects: held('claim-boost-again-2') });
    expect(other.operations).toEqual([{ type: 'applyEffect', holder: 'ally', id: 'claim-boost-other-2', source: 'claim:other:weapon-20', effect,
      params: {} }]);
  });
});
