// Task K2: v1 `witchGrant` (circle, moonbeam) -> `Effect.linked`, and v1 `endOnSourceSevere` -> an end on the applying actor.
// The shared fixture k2-linked-grants.json pins v1's code-defined linked effects, which LinkedGrantsTest checks against v1's
// WitchEffects; the host halves (LinkedGrants, the source damage producer) are LinkedGrantsTest.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { derivedStats, syncDerived, type ActiveEffect } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { v1CatalogText } from '../catalog-fixtures';
import { loadCatalogSources } from './catalog';
import { convertV1Automation, convertV1Effect } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { endEffects } from './lifecycle';
import type { Automation, Effect, Step } from './schema';
import { rollOptionViews } from './surfaces';
import type { Automation as V1Automation } from './v1-types';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k2-linked-grants.json', import.meta.url));

/** The v1 automation of the first class feature of that name (the v1 originals; R3 rewrote converting entries as v2). */
function v1Feature(name: string): V1Automation {
  let found: V1Automation | undefined;
  const walk = (node: unknown): void => {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) { node.forEach(walk); return; }
    const record = node as Record<string, unknown>;
    if (!found && record.name === name && record.automation) found = record.automation as V1Automation;
    Object.values(record).forEach(walk);
  };
  walk(JSON.parse(v1CatalogText('classes')));
  if (!found) throw new Error(`No v1 feature ${name}`);
  return structuredClone(found);
}

/** The effect the feature's first action applies, v1 and converted. */
function applied(name: string): { v1: Record<string, unknown>; v2: Effect } {
  const v1 = v1Feature(name);
  const action = v1.actions![0] as unknown as { steps: { op: string; effect: Record<string, unknown> }[] };
  const automation = convertV1Automation(structuredClone(v1), 'classes', '/automation', new Map(), undefined, name, { source: name }) as unknown as Automation;
  const steps: Step[] = [];
  const walk = (list: readonly Step[]) => list.forEach(step => { steps.push(step); if (step.type === 'branch') { walk(step.then); walk(step.else ?? []); } });
  for (const rule of automation.rules) walk(rule.steps);
  const step = steps.find((item): item is Extract<Step, { type: 'applyEffect' }> => item.type === 'applyEffect')!;
  return { v1: action.steps.find(item => item.op === 'effect')!.effect, v2: step.effect };
}

/** A recipient's copy of a grant, as LinkedGrants stores it (the G1 instance fields plus linkedFrom). */
function linkedCopy(grant: Effect, holder: string, grantId: string, sourceKey: string, source: string): Record<string, unknown> {
  const { duration, ...definition } = structuredClone(grant.linked!.effect);
  return { ...definition, id: `linked-${holder}:${grantId}`, until: duration, source, sourceActorId: holder, sourceKey, params: {},
    linkedFrom: `${holder}:${grantId}` };
}

/** v1's linked effect for the kind (WitchEffects.linked), as LinkedGrantsTest checks against v1's code. */
const V1_LINKED: Record<string, Record<string, unknown>> = {
  circle: { name: 'Circle of Power benefits', kind: 'buff', until: 'rest', witchLinked: 'circle', source: 'Circle of Power',
    text: '+2 damage thresholds, +2 Evasion, and +2 attack rolls while within the Circle of Power. '
      + 'Remove these benefits manually when you leave the circle; a new activation grants them again.',
    modifiers: [{ stat: 'thresholds', value: 2 }, { stat: 'evasion', value: 2 }],
    rollOptions: [{ id: 'circle', label: 'Circle of Power', roll: 'attack', value: 2, defaultOn: true }] },
  moonbeam: { name: 'Moonbeam benefits', kind: 'buff', until: 'scene', witchLinked: 'moonbeam', source: 'Moonbeam',
    text: '+1 Spellcast while within the Close-range moonlight, and you can see through illusions. '
      + 'Remove these benefits manually when you leave the moonlight.',
    rollOptions: [{ id: 'moonbeam', label: 'Moonbeam', roll: 'spellcast', value: 1, defaultOn: true }] },
};
const GRANTS = [{ kind: 'circle', feature: 'Circle of Power' }, { kind: 'moonbeam', feature: 'Moonbeam' }] as const;
const SEVERE = ['Patron’s Mantle', 'Blood Maledict'];

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeWeapons = []; c.hp.on = 0; c.stress.on = 0; c.hope.on = 2; c.armorTrack.on = 0;
  return c;
}

function holding(effect: Record<string, unknown>): CharacterSheet {
  const c = sheet();
  c.effects.push(structuredClone(effect) as unknown as ActiveEffect);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function problem(fn: () => unknown): { path: string; code: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    return (error as CatalogValidationError).diagnostics[0];
  }
  throw new Error('converted');
}

function fixture() {
  return {
    description: 'Task K2. grants: the v1 grant effect a feature applies and its v2 conversion; v1Linked: v1\'s linked effect of each kind for the holder "witch", grant id "grant" and sourceKey "feat:<feature>" (WitchEffects.linked; LinkedGrantsTest checks it against v1\'s code). sourceSevere: the v1 effect and its v2 conversion.',
    grants: GRANTS.map(({ kind, feature }) => ({ kind, feature, ...applied(feature) })),
    v1Linked: Object.fromEntries(GRANTS.map(({ kind, feature }) => [kind, { ...V1_LINKED[kind], id: 'witch-witch:grant',
      sourceActorId: 'witch', sourceKey: `feat:${feature}`, activationId: 'grant' }])),
    sourceSevere: SEVERE.map(feature => ({ feature, ...applied(feature) })),
  };
}

describe('K2 linked grants (witchGrant -> Effect.linked)', () => {
  it('writes the shared fixture', () => {
    const value = fixture();
    if (process.env.UPDATE_K2_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(value, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(value)));
  });

  it('Circle of Power and Moonbeam apply a grant effect with v1\'s duration that links the code-defined effect to the party', () => {
    const circle = applied('Circle of Power').v2;
    expect(circle).toMatchObject({ key: 'Circle of Power', duration: 'rest', stacking: 'replaceKey',
      while: { expr: 'resources["circle-of-power"] > 0' }, linked: { to: 'party', effect: { key: 'Circle of Power benefits', duration: 'rest' } } });
    const moon = applied('Moonbeam').v2;
    expect(moon).toMatchObject({ key: 'Moonbeam source', duration: 'scene', linked: { to: 'party', effect: { name: 'Moonbeam benefits', duration: 'scene' } } });
    expect(moon.linked!.effect.automation!.rules.map(rule => rule.id)).toEqual(['option-moonbeam']);
    // The converted catalogs load (validate) with the grant.
    const entry = { id: 'example', name: 'Example', automation: { rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' },
      texts: { button: 'Use', reportTitle: 'Example - Use' }, steps: [{ type: 'applyEffect', effect: circle }] }] } };
    expect(loadCatalogSources({ format: 'dmmap-daggerheart', version: 2, category: 'classes', label: 'K2', entries: [entry] }).sources)
      .toEqual([expect.objectContaining({ status: 'v2' })]);
  });

  it('keeps v1\'s grant duration whatever the definition says', () => {
    const effect = convertV1Effect({ name: 'Moon', kind: 'buff', until: 'manual', witchGrant: 'moonbeam' }, false);
    expect(effect.duration).toBe('scene');
  });

  it('rejects a circle bound to another pool and a moonbeam with tokens (task Z1 converts the item-held and token-mirror kinds)', () => {
    expect(problem(() => convertV1Effect({ name: 'X', kind: 'buff', witchGrant: 'circle', tokenResource: 'other' }, false)))
      .toMatchObject({ path: '/effect/witchGrant', code: 'v1-ambiguous' });
    // v1 ends a circle grant when its kind's pool is empty, also when the definition names no tokenResource (task Z1).
    expect(convertV1Effect({ name: 'X', kind: 'buff', witchGrant: 'circle' }, false).while).toEqual({ expr: 'resources["circle-of-power"] > 0' });
    expect(problem(() => convertV1Effect({ name: 'X', kind: 'buff', witchGrant: 'moonbeam', tokenResource: 'moon' }, false)))
      .toMatchObject({ path: '/effect/tokenResource', code: 'v1-ambiguous' });
    expect(problem(() => convertV1Effect({ name: 'X', kind: 'buff', witchGrant: 'storm' }, false))).toMatchObject({ path: '/effect/witchGrant' });
  });

  it.each(GRANTS.map(grant => [grant.kind, grant] as const))('%s: a recipient\'s v2 copy gives the same totals and roll option as v1\'s linked effect', async (kind, { feature }) => {
    const grant = applied(feature).v2;
    // v1's linked effect (its fold and roll options are retired, task M2) gave V1_LINKED's modifiers and its one roll option.
    const c2 = holding(linkedCopy(grant, 'witch', 'grant', 'feat:' + feature, feature));
    const plain = sheet();
    syncDerived(plain);
    const base = derivedStats(plain);
    expect(derivedStats(c2)).toEqual(kind === 'circle' ? { ...base, evasion: base.evasion + 2, major: base.major + 2, severe: base.severe + 2 } : base);
    const tags = kind === 'circle' ? ['attack', 'action', 'trait:Agility'] : ['spellcast', 'action', 'trait:Presence'];
    const v1 = (V1_LINKED[kind].rollOptions as { label: string; value: number; defaultOn: boolean }[]).map(option => [option.label, option.value, option.defaultOn]);
    expect(v1).toHaveLength(1);
    const ctx = sheetContext(c2, { sources: sheetSources(c2).sources });
    const event = sheetRollEvent(c2, { tags });
    const views = (await rollOptionViews(ctx, sheetSources(c2).sources, event.roll, event.meta, () => ({ actor: c2.name })))
      .filter(view => view.name === V1_LINKED[kind].name);
    expect(views.map(view => [view.text, view.value, view.checked]))
      .toEqual(v1);
    // Not offered on other rolls, as v1.
    const other = kind === 'circle' ? ['spellcast', 'action', 'trait:Presence'] : ['attack', 'action', 'trait:Agility'];
    const otherEvent = sheetRollEvent(c2, { tags: other });
    expect((await rollOptionViews(ctx, sheetSources(c2).sources, otherEvent.roll, otherEvent.meta, () => ({ actor: c2.name })))
      .filter(view => view.name === V1_LINKED[kind].name)).toEqual([]);
  });
});

describe('K2 endOnSourceSevere -> an end on the applying actor', () => {
  it.each(SEVERE.map(name => [name]))('%s: ends on the applying actor\'s Severe damage', name => {
    const { v2 } = applied(name);
    expect(v2.ends).toEqual([{ event: 'damage.after', actor: 'source', when: { expr: 'event.damage.severity >= 3' } }]);
    expect(v2.stacking).toBe('replaceKey');
  });

  it('the holder\'s own damage.after does not run it (the host runs it from the applying actor\'s damage notification)', () => {
    const { v2 } = applied('Blood Maledict');
    const { duration, ...definition } = v2;
    const c = holding({ ...definition, id: 'maledict', until: duration, source: 'Blood Maledict', sourceActorId: 'me', sourceKey: 'feat:Blood Maledict', params: {} });
    const result = endEffects(c, { event: 'damage.after', data: { damage: { amount: 12, severity: 4, markedHp: 3, type: 'physical' } } });
    expect(result.ended).toEqual([]);
    expect(c.effects.map(effect => effect.name)).toEqual(['Blood Maledict']);
  });

  it('replaces it on every character on a host-run action, as v1\'s host does (task K8: replaceSourceEverywhere)', () => {
    const stacking = (action: Record<string, unknown>) => {
      const converted = convertV1Automation({ actions: [{ id: 'use', label: 'Use', ...action,
        steps: [{ op: 'effect', effect: { name: 'X', kind: 'buff', endOnSourceSevere: true } }] }] }, 'classes', '/automation');
      let found: string | undefined;
      JSON.stringify(converted, (key, value) => { if (key === 'stacking') found = value; return value; });
      return found;
    };
    expect(stacking({ target: 'actor' })).toBe('replaceSourceEverywhere');
    expect(stacking({ hostOwned: true })).toBe('replaceSourceEverywhere');
    // A claimed benefit is applied by the claim, without the feature action's sweep: still not converted.
    const claim = { actions: [{ id: 'use', label: 'Use', chatBenefits: [{ id: 'b', label: 'B',
      steps: [{ op: 'effect', effect: { name: 'X', kind: 'buff', endOnSourceSevere: true } }] }] }] };
    expect(problem(() => convertV1Automation(claim, 'classes', '/automation')))
      .toMatchObject({ path: '/automation/actions/0/chatBenefits/0/steps/0/effect/endOnSourceSevere', code: 'v1-host-stacking' });
  });
});
