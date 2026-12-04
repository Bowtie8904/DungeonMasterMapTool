// A shared step zone and a use restore on live sheets, with test cards modelled on Zone of Protection and Invigoration.
// - Test Step Zone Card: the cast sets the caster's pool of remaining steps, the claimed zone binds it (`bindPool {actor: "source"}`)
//   and its damage.before rule reduces by the shown value (`steps + 1 - remaining`) and spends one step; the zone ends with the last step.
// - Test Restore Use Card: a plain chat roll of the Hope spent, read by the card's own trigger (`containsDie`), and a `restoreUse`
//   step that restores a spent use listed in the host-linked copies.
// The host halves are OnlineSessionServerTest.liveV2ZoneOfProtection... and liveV2InvigorationRestores..., and Z5HostTest.
import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sharedText } from '../daggerheart/text-catalog';
import { syncAutomationState } from '../daggerheart/automation-state';
import { availableMitigations, applyDamage, computeDamage } from '../daggerheart/damage';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncEffectDependencies } from '../daggerheart/engine';
import { rollContext, PLAIN_ROLL_TAG } from '../daggerheart/rollbuttons';
import { buildBatch } from '../daggerheart/automation/batch';
import { linkedActorSnapshot, sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, sourcePoolKey, type RuntimeSource } from './runtime';
import type { Automation, Effect, SpentUse, Step } from './schema';
import { actionReport, resourceViews } from '../daggerheart/automation/surfaces';
import { FakeElement, installFakeDom } from '../test-support/fake-dom';
import { resourceField } from '../daggerheart/automation/widgets';

const CASTER = 'pc-1';
const ALLY = 'pc-2';
type Entry = { id: string; name: string; automation?: Automation; domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const liveEntry = (id: string): Entry => testEntry<Entry>('domain-cards', id);
const ZONE = liveEntry('test-step-zone-card');
const RESTORE = liveEntry('test-restore-use-card');
const automationOf = (id: string): Automation => structuredClone(liveEntry(id).automation)!;

function bare(name: string): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = [];
  c.resources = {}; c.name = name; c.level = 6; c.activeArmor = undefined as never;
  c.hp.on = 0; c.hp.slots = 8; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 4; c.hope.slots = 6; c.armorTrack.on = 0; c.armorTrack.slots = 3;
  c.scars = 0; c.permanentHp = 0;
  return c;
}

function cardHolder(id: string): CharacterSheet {
  const c = bare('Caster');
  const e = liveEntry(id);
  c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: e.cardType as 'Spell', recall: e.recall!, text: e.text ?? '',
    automation: automationOf(id) as never });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const sourceOf = (c: CharacterSheet, name: string): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(source => source.name === name)!;
};

async function run(c: CharacterSheet, src: RuntimeSource, rule: string, event: Record<string, unknown> | undefined,
  answers: { amount?: number; choose?: (options: { id: string; label: string }[]) => string[] } = {},
  actors: Record<string, unknown> = {}, selfUses?: SpentUse[]) {
  const sources = sheetSources(c).sources;
  let ids = 0;
  const base = sheetContext(c, { sources, ...selfUses && { selfUses } });
  const posted: unknown[] = [];
  const ctx = { ...base, state: { ...base.state, actors: { ...base.state.actors, ...actors } as never },
    rollDie: () => 1, createId: () => `z5-${ids++}`,
    interactions: {
      requestAmount: () => answers.amount ?? 1,
      choose: (request: { options: { id: string; label: string }[] }) => answers.choose?.(request.options) ?? [],
      requestChatRoll: (request: unknown) => { posted.push(request); return true; },
    } };
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, rule, event);
  return { ctx, before, result, sources, posted };
}

const walk = (steps: readonly Step[], out: Effect[] = []): Effect[] => {
  for (const step of steps) {
    if (step.type === 'applyEffect') out.push(step.effect);
    if (step.type === 'branch') { walk(step.then, out); walk(step.else ?? [], out); }
    if (step.type === 'forEach') walk(step.steps, out);
  }
  return out;
};

describe('a shared step zone', () => {
  const live = automationOf(ZONE.id);
  const claim = live.rules.find(rule => rule.id === 'trigger-activate-claim-join')!;
  const zone = walk(claim.steps)[0];
  /** The caster's pool: its id, label and the number of steps a cast sets. */
  const resource = live.rules.find(rule => rule.id === 'resources')!.steps[0] as { id: string; label: string; max: number };
  const POOL = resource.id;
  const STEPS = resource.max;
  const mitigation = zone.automation!.rules.find(rule => rule.trigger.type === 'event')!;
  const LABEL = mitigation.label!;
  const castEvent = (total: number) => ({ roll: rollEventData(rollEventContext({ kind: 'action', tags: ['action', 'spellcast', `card:${ZONE.name}`] }),
    { total, duality: { hope: 9, fear: 7 }, difficulty: 16 }) });

  it('casts on a Spellcast success: one use per long rest, the steps, the marker of the cast, its line and invitation', async () => {
    const c = cardHolder(ZONE.id);
    const src = sourceOf(c, ZONE.name);
    const cast = live.rules.find(rule => rule.id === 'trigger-activate')!;
    expect(cast.invite).toEqual({ rules: ['trigger-activate-claim-join'], allowSourceOwner: true });
    expect(cast.presentation).toEqual({ explicitReport: true });
    const { result, before, sources } = await run(c, src, 'trigger-activate', castEvent(17));
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[POOL]).toBe(STEPS);
    expect(result.state.actors.self.effects.map(effect => effect.key)).toEqual([zone.requiresSourceEffect]);
    expect(result.state.sources[src.key]?.counters?.source).toMatchObject({ used: 1, per: 'longRest' });
    expect(actionReport(sheetContext(c, { sources }), src, cast, result, { actor: c.name }).lines)
      .toEqual([(cast.steps.find(step => step.type === 'report') as { text: string }).text]);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: CASTER }, source: src, sources, rule: 'trigger-activate' });
    expect(request.operations.map(op => op.type)).toEqual(['use', 'change', 'applyEffect', 'report']);
  });

  it('the claimed zone reduces each damage by the shared value and spends a step, and ends after the last step', () => {
    expect(zone).toMatchObject({ requiresSourceEffect: expect.any(String), while: { expr: `resources["${POOL}"] > 0` } });
    const line = (mitigation.steps.find(step => step.type === 'report') as { text: string }).text;
    for (const amount of [3, 7, 12, 19]) {
      const v2 = bare('Ally');
      const { duration, ...definition } = structuredClone(zone);
      v2.effects.push({ ...definition, id: 'zone-1', until: duration, source: ZONE.name, sourceActorId: CASTER,
        sourceKey: `claim:${CASTER}:card-1`, params: {} } as never);
      v2.resources = { [sourcePoolKey(CASTER, POOL)]: STEPS };
      expect(syncAutomationState(v2)).toBeUndefined();
      for (let value = 1; value <= STEPS; value++) {
        v2.hp.on = 0;
        const options = availableMitigations(v2);
        const option = options.find(item => item.option.label === LABEL)!;
        expect(option, `${value}`).toBeDefined();
        const result = computeDamage(v2, options, { damage: amount, type: 'physical', armor: false, selected: new Set([option.id]) }, () => 1);
        const two = { result, summary: applyDamage(v2, result, 'physical', () => 1) };
        // The damage reduced by the shared value, then marked as unmitigated damage of that size would be.
        const plain = computeDamage(bare('Plain'), [], { damage: Math.max(0, amount - value), type: 'physical', armor: false, selected: new Set() }, () => 1);
        expect(two.result.damage, `${amount}/${value}`).toBe(Math.max(0, amount - value));
        expect(two.result.final, `${amount}/${value}`).toBe(plain.final);
        expect(two.result.hp, `${amount}/${value}`).toBe(plain.hp);
        expect(v2.hp.on).toBe(plain.hp);
        // The zone's line, and the shared value raised by one (one step fewer).
        expect(two.summary).toContain(line.replace('{amount}', String(value)));
        expect(v2.resources![sourcePoolKey(CASTER, POOL)]).toBe(STEPS - value);
      }
      // The last use spent the last step: the zone ends.
      syncEffectDependencies(v2);
      expect(v2.effects).toEqual([]);
    }
  });

  it('shows the zone value (1 at the cast, up to the steps, none without a zone) on the caster card and the holder effect, not the stored steps', async () => {
    installFakeDom();
    const shown = async (c: CharacterSheet, name: string) => {
      const { sources } = sheetSources(c);
      const source = sources.find(item => item.name === name)!;
      const view = (await resourceViews(sheetContext(c, { sources }), source)).find(item => item.id === POOL)!;
      const input = (resourceField(view, async () => { throw new Error('a displayed value is read-only'); }) as unknown as FakeElement).querySelector('input')!;
      return { view, value: input.value, readOnly: input.readOnly };
    };
    const caster = cardHolder(ZONE.id);
    const holder = bare('Ally');
    const { duration, ...definition } = structuredClone(zone);
    holder.effects.push({ ...definition, id: 'zone-1', until: duration, source: ZONE.name, sourceActorId: CASTER,
      sourceKey: `claim:${CASTER}:card-1`, params: {} } as never);
    // No zone: nothing (0), though the stored pool holds no step either.
    expect((await shown(caster, ZONE.name)).value).toBe('0');
    holder.resources = { [sourcePoolKey(CASTER, POOL)]: 0 };
    expect(syncAutomationState(holder)).toBeUndefined();
    for (let steps = STEPS; steps >= 1; steps--) {
      const value = String(STEPS + 1 - steps);
      caster.resources = { [POOL]: steps };
      holder.resources = { [sourcePoolKey(CASTER, POOL)]: steps };
      const own = await shown(caster, ZONE.name);
      expect(own, `${steps}`).toMatchObject({ value, readOnly: true, view: { value: steps, shown: STEPS + 1 - steps } });
      const held = await shown(holder, zone.name);
      expect(held, `${steps}`).toMatchObject({ value, readOnly: true, view: { label: resource.label, value: steps, shown: STEPS + 1 - steps } });
    }
  });

  it('shows one zone field on the caster who joined their own zone, and its use advances the value from 1 to 2', async () => {
    installFakeDom();
    const caster = cardHolder(ZONE.id);
    const { duration, ...definition } = structuredClone(zone);
    // The caster joins their own zone: an effect applied by the caster, binding the caster's own pool through the host mirror.
    caster.effects.push({ ...definition, id: 'zone-1', until: duration, source: ZONE.name, sourceActorId: CASTER,
      sourceKey: `claim:${CASTER}:card-1`, params: {} } as never);
    caster.resources = { [POOL]: STEPS, [sourcePoolKey(CASTER, POOL)]: STEPS };
    expect(syncAutomationState(caster)).toBeUndefined();
    const fields = async (ownActor: string | undefined) => {
      const { sources } = sheetSources(caster);
      const ctx = { ...sheetContext(caster, { sources }), ...ownActor && { ownActor } };
      const views = (await Promise.all(sources.map(source => resourceViews(ctx, source)))).flat().filter(view => view.label === resource.label);
      return views.map(view => (resourceField(view) as unknown as FakeElement).querySelector('input')!.value);
    };
    // A context that does not know its character lists the binding too; the caster's own sheet does not.
    expect(await fields(undefined)).toEqual(['1', '1']);
    expect(await fields(CASTER)).toEqual(['1']);
    for (let value = 1; value < STEPS; value++) {
      const options = availableMitigations(caster);
      const option = options.find(item => item.option.label === LABEL)!;
      const result = computeDamage(caster, options, { damage: 12, type: 'physical', armor: false, selected: new Set([option.id]) }, () => 1);
      applyDamage(caster, result, 'physical', () => 1);
      // The caster's own pool is settled by the host to the mirror's value, as for any holder's use.
      expect(caster.resources![sourcePoolKey(CASTER, POOL)]).toBe(STEPS - value);
      caster.resources![POOL] = STEPS - value;
      expect(await fields(CASTER)).toEqual([String(value + 1)]);
    }
  });
});

describe('a use restore after a plain roll of Hope dice', () => {
  const live = automationOf(RESTORE.id);
  const TAG = `featureAction:card:${RESTORE.name}:restore`;
  const uses = (used: number): SpentUse[] => [{ key: 'v2:card-9/source', name: 'Second Wind', used, max: 1, per: 'rest' }];
  const allySnapshot = (spent: SpentUse[]) => ({ ...linkedActorSnapshot({ id: ALLY, name: 'Ally', level: 3, hp: { on: 0, slots: 6 }, stress: { on: 0, slots: 6 },
    hope: { on: 2, slots: 6 }, armorTrack: { on: 0, slots: 3 }, permanentHp: 0, lockedHp: 0, effects: [], spentUses: spent }) });
  const hopeRoll = (faces: number[]) => ({ roll: rollEventData(rollEventContext({ kind: 'plain', tags: [TAG] }),
    { total: faces.reduce((a, b) => a + b, 0), faces }) });

  it('spends the chosen Hope and posts that many d6 as a plain roll with its lines, tagged for the card\'s trigger', async () => {
    const c = cardHolder(RESTORE.id);
    const src = sourceOf(c, RESTORE.name);
    const { result, posted } = await run(c, src, 'action-restore', undefined, { amount: 3 });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // The selected Hope is paid and "<amount>d6" rolled (not damage).
    expect(result.state.actors.self.tracks.hope.current).toBe(1);
    const declared = live.rules.find(rule => rule.id === 'action-restore')!.steps.find(step => step.type === 'requestChatRoll') as unknown as
      { sides: number; consequence: string; action: string };
    expect(posted).toEqual([expect.objectContaining({ count: 3, sides: declared.sides, consequence: declared.consequence.replace('{amount}', '3'),
      action: declared.action })]);
    expect(JSON.stringify(posted)).not.toContain('damage');
    const trigger = live.rules.find(rule => rule.id === 'trigger-restore-use')!;
    expect(trigger.trigger).toMatchObject({ type: 'roll', phase: 'after', on: `source:${TAG}`, audience: 'self' });
  });

  it('restores one spent use of another character from its host-linked listing', async () => {
    const c = cardHolder(RESTORE.id);
    const src = sourceOf(c, RESTORE.name);
    let offered: { id: string; label: string }[] = [];
    const { result, before, sources } = await run(c, src, 'trigger-restore-use', hopeRoll([2, 6]),
      { choose: options => { offered = options; return [options.at(-1)!.id]; } }, { [ALLY]: allySnapshot(uses(1)) },
      [{ key: 'card:Old Spell', name: 'Old Spell', used: 1, max: 2, per: 'longRest' }]);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // The character's own spent uses first, then the others'.
    expect(offered).toEqual([{ id: 'self|card:Old Spell', label: 'Caster: Old Spell (1/2 used, longRest)' },
      { id: `${ALLY}|v2:card-9/source`, label: 'Ally: Second Wind (1/1 used, rest)' }]);
    expect(result.operations.filter(op => op.type === 'restoreUse')).toEqual([{ type: 'restoreUse', source: src.key, holder: ALLY,
      key: 'v2:card-9/source', used: 1, name: 'Second Wind', actorName: 'Ally' }]);
    expect(result.state.actors[ALLY].spentUses).toEqual(uses(0));
    const rule = live.rules.find(item => item.id === 'trigger-restore-use')!;
    expect(actionReport(sheetContext(c, { sources }), src, rule, result, { actor: c.name }).lines)
      .toEqual([sharedText('report.restoreUse', { actor: 'Ally', name: 'Second Wind' })]);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: CASTER, [ALLY]: ALLY }, source: src, sources, rule: 'trigger-restore-use' });
    expect(request.operations).toEqual([{ type: 'restoreUse', source: src.key, holder: ALLY, key: 'v2:card-9/source', used: 1, name: 'Second Wind', actorName: 'Ally' }]);
  });

  // rollContext keys this on the card name Invigoration (a name-keyed rule of daggerheart/rollbuttons.ts), so this test names it.
  it('an Invigoration plain roll is no roll context, while a roll of the same tag without the plain-roll tag is', () => {
    const TAG = 'featureAction:card:Invigoration:restore';
    const roll = (source: string) => ({ id: 1, ts: 1, from: 'P', fromId: 'p', actorId: 'pc-1', expression: '0+2d6', rolls: [6, 2], total: 8,
      kind: 'dice', source }) as never;
    expect(rollContext(roll(TAG))).toMatchObject({ kind: 'damage', dice: [6, 2] });
    expect(rollContext(roll(`${TAG},${PLAIN_ROLL_TAG}`))).toBeNull();
  });

  it('fails with its message when no character has a spent use', async () => {
    const c = cardHolder(RESTORE.id);
    const src = sourceOf(c, RESTORE.name);
    const { result } = await run(c, src, 'trigger-restore-use', hopeRoll([6]), { choose: options => [options[0].id] }, { [ALLY]: allySnapshot(uses(0)) });
    expect(result.status).toBe('failed');
    expect(JSON.stringify(result)).toContain(JSON.stringify(sharedText('blocked.restoreUse.none')).slice(1, -1));
  });
});
