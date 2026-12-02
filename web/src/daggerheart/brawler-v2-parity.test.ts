// Task F2: v1/v2 parity of Brawler stances and Focus (Automation.stances, ActionDef.shiftStance, ActionDef.refocus and the
// stance effect marker EffectDef.stance) from the real catalog entries. The v1 path is brawler.ts; the v2 path is the
// converted source run by the generic runtime and reported by the generic surfaces, with the stance as the source's
// `stance` mode.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { convertV1Automation, convertV1Effect } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { CANCELLED, runRule, type RuntimeContext, type RuntimeSource } from '../automation-v2/runtime';
import { actionReport, modeViews, sourceView } from '../automation-v2/surfaces';
import type { Automation as V2Automation, Effect } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { refocus, shiftStance } from './brawler';
import { emptyCharacter, type CharacterSheet, type TraitName } from './data';
import type { ActionDef, ActiveEffect, Automation, EffectDef } from './engine';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Entry = { id: string; features: Array<{ name: string; automation: Automation }> };
const foundation = (JSON.parse(readFileSync(fileURLToPath(new URL('../../../dmmap-daggerheart/classes.json', import.meta.url)), 'utf8')) as
  { entries: Entry[] }).entries.find(entry => entry.id === 'brawler-martial-artist-foundation')!;
const catalogFeature = (name: string) => structuredClone(foundation.features.find(feature => feature.name === name)!.automation);

/**
 * The real Stance Fighter stances and shift actions. Its roll triggers (`check`, F3), `grantsFeatures` (K) and the Stable
 * stance's mitigation (L) belong to other tasks, so this source keeps only the fields F2 converts.
 */
function stanceFighter(): Automation {
  const real = catalogFeature('Stance Fighter');
  return { actions: real.actions, stances: real.stances!.filter(stance => !stance.effect.mitigation) };
}
const focusFeature = (): Automation => catalogFeature('Focus');
const v2 = (auto: Automation): Automation => convertV1Automation(structuredClone(auto), 'classes', '/automation') as unknown as Automation;

function sheet(version: 1 | 2, setup: (c: CharacterSheet) => void = () => undefined): CharacterSheet {
  const c = emptyCharacter('Kai');
  c.mancer = { done: true };
  c.features = [
    { source: 'Subclass foundation', name: 'Stance Fighter', text: '', automation: version === 1 ? stanceFighter() : v2(stanceFighter()) },
    { source: 'Subclass foundation', name: 'Focus', text: '', automation: version === 1 ? focusFeature() : v2(focusFeature()) },
  ];
  c.knownStances = ['Reliable', 'Favored', 'Aggressive'];
  c.resources = { focus: 3 };
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const key = (name: string) => `feat:${name}`;
const v1Action = (c: CharacterSheet, feature: string, id: string): [Automation, ActionDef] => {
  const auto = c.features.find(f => f.name === feature)!.automation!;
  return [auto, auto.actions!.find(action => action.id === id)!];
};

function v2Source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(source => source.name === name)!;
}

function context(c: CharacterSheet, answers: string[][] = [], faces: number[] = []): RuntimeContext {
  const queue = [...answers];
  const dice = [...faces];
  return { ...sheetContext(c, { sources: sheetSources(c).sources }), createId: (() => { let n = 0; return () => `effect-${++n}`; })(),
    rollDie: () => dice.shift() ?? 1, interactions: { choose: () => queue.shift() ?? CANCELLED } };
}

async function runV2(c: CharacterSheet, source: string, rule: string, answers: string[][] = [], faces: number[] = []) {
  const ctx = context(c, answers, faces);
  const src = v2Source(c, source);
  const result = await runRule(ctx, src, rule);
  return { ctx, source: src, result, rule: src.automation.rules.find(item => item.id === rule)! };
}

async function v2Report(c: CharacterSheet, source: string, rule: string, answers: string[][] = [], faces: number[] = []) {
  const run = await runV2(c, source, rule, answers, faces);
  if (run.result.status !== 'completed') throw new Error(JSON.stringify(run.result));
  return { ...run, completed: run.result, report: actionReport(run.ctx, run.source, run.rule, run.result, { actor: c.name }) };
}

/** The v1 effect without its sheet-instance fields, converted like any v1 effect, for comparison with the v2 mode effect. */
function v1EffectAsV2(c: CharacterSheet): Effect {
  const { id: _id, source: _source, stance, until, ...definition } = c.effects.find(effect => effect.stance)! as EffectDef & { id: string; source?: string };
  expect(stance).toBe(true);
  expect(until).toBe('scene');
  return convertV1Effect({ ...definition, until, ...!definition.modifiers?.length && { modifiers: undefined } }, false);
}

/** The end conditions of a converted stance's mode effect: v1's two drop rules. */
const STANCE_ENDS: NonNullable<Effect['ends']> = [
  { event: 'damage.after', when: { expr: 'event.damage.amount > 0 && event.damage.severity >= 3' } },
  { event: 'hp.marked', when: { expr: 'event.marked.damage && actor.tracks.hp.marked >= actor.tracks.hp.max' } },
];

const withoutEnds =(effect: Effect) => { const { ends: _ends, ...rest } = effect; return rest; };

describe('F2 stance shift parity', () => {
  it.each([
    ['Reliable', undefined],
    ['Favored', 'Finesse' as TraitName],
    ['Aggressive', undefined],
  ])('shifts into %s with the same cost, effect and report as v1', async (stance, trait) => {
    const c1 = sheet(1, c => { c.level = 5; });
    const [auto, action] = v1Action(c1, 'Stance Fighter', 'shift');
    const lines = shiftStance(c1, key('Stance Fighter'), auto, action, stance, trait);

    const c2 = sheet(2, c => { c.level = 5; });
    const { completed, report } = await v2Report(c2, 'Stance Fighter', 'action-shift', [[stance], ...trait ? [[trait]] : []]);
    expect(report).toEqual({ title: 'Stance Fighter', lines });
    expect(c1.resources!.focus).toBe(2);
    expect(completed.state.actors[sheetContext(c2).actor].effects).toHaveLength(1);
    expect(completed.operations).toContainEqual(expect.objectContaining({ type: 'spend', amount: 1 }));
    const applied = completed.operations.find(op => op.type === 'applyEffect')!.effect as unknown as Effect;
    expect(withoutEnds(applied)).toEqual(withoutEnds(v1EffectAsV2(c1)));
    expect(applied.ends).toEqual(STANCE_ENDS);
    const source = Object.keys(completed.state.sources).find(k => completed.state.sources[k].modes)!;
    expect(completed.state.sources[source].modes).toEqual({ stance: { mode: stance, effect: 'effect-1' } });
  });

  // Not a parity test: nothing runs effect end conditions until G3a's effect lifecycle. This evaluates the converted
  // conditions against the damage.after and hp.marked event data, beside v1's drop rule in damage.ts
  // (`!negated && final >= 3`, or all HP marked).
  it('emits stance end conditions that hold for unnegated Severe damage and the last HP marked (G3a runs them)', async () => {
    const c = sheet(2, c => { c.hp = { slots: 6, total: 12, on: 0 }; });
    const ctx = sheetContext(c, { sources: sheetSources(c).sources });
    const probe = async (index: number, event: Record<string, unknown>, hpMarked = 0) => {
      const end = STANCE_ENDS[index];
      const source: RuntimeSource = { key: 'probe', kind: 'feature', id: 'probe', name: 'Probe', category: 'classes', automation: { rules: [
        { id: 'end', trigger: { type: 'event', event: end.event }, steps: [{ type: 'let', value: end.when!, as: 'ends' }] }] } };
      const self = ctx.state.actors[ctx.actor];
      const state = { ...ctx.state, actors: { ...ctx.state.actors, [ctx.actor]: { ...self, tracks: { ...self.tracks, hp: { ...self.tracks.hp, marked: hpMarked } } } } };
      const result = await runRule({ ...ctx, state }, source, 'end', event);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      return result.results.ends;
    };
    const damage = (amount: number, severity: number) => ({ damage: { amount, severity, markedHp: severity, type: 'physical' } });
    expect(await probe(0, damage(14, 3))).toBe(true);
    expect(await probe(0, damage(30, 4))).toBe(true);
    expect(await probe(0, damage(8, 2))).toBe(false);
    // A negated hit reports no damage (v1's result damage is 0 when negated), so it keeps the stance even at Severe.
    expect(await probe(0, damage(0, 3))).toBe(false);
    expect(await probe(1, { marked: { count: 1, damage: true, stress: 0 } }, 6)).toBe(true);
    expect(await probe(1, { marked: { count: 1, damage: true, stress: 0 } }, 5)).toBe(false);
    // A manual HP mark (any other saved sheet change, task G3a) never drops the stance, as in v1.
    expect(await probe(1, { marked: { count: 1, damage: false, stress: 0 } }, 6)).toBe(false);
  });

  it('keeps the Otherworldly damage type choice as data rather than by the stance name', async () => {
    const setup = (c: CharacterSheet) => { c.level = 5; c.knownStances = ['Otherworldly']; };
    const c1 = sheet(1, setup);
    const [auto, action] = v1Action(c1, 'Stance Fighter', 'shift');
    shiftStance(c1, key('Stance Fighter'), auto, action, 'Otherworldly');
    expect(c1.effects[0]).toMatchObject({ name: 'Otherworldly', damageTypeChoice: true, stance: true });
    const c2 = sheet(2, setup);
    const { completed } = await v2Report(c2, 'Stance Fighter', 'action-shift', [['Otherworldly']]);
    const applied = completed.operations.find(op => op.type === 'applyEffect')!.effect as unknown as Effect;
    expect(applied.automation?.rules).toEqual([{ id: 'damage-rules', trigger: { type: 'passive' }, steps: [{ type: 'damageRules', typeChoice: true }] }]);
  });

  it('ends the active stance when shifting into another, as v1 does', async () => {
    const active = (c: CharacterSheet) => { c.level = 5; };
    const stance = (c: CharacterSheet) => c.effects.push({ id: 'old', name: 'Reliable', kind: 'buff', until: 'scene', stance: true,
      modifiers: [{ roll: 'attack', value: 1 }], source: 'Stance Fighter' });
    const setup = (c: CharacterSheet) => { active(c); stance(c); };
    const c1 = sheet(1, setup);
    const [auto, action] = v1Action(c1, 'Stance Fighter', 'shift');
    const lines = shiftStance(c1, key('Stance Fighter'), auto, action, 'Aggressive');
    expect(c1.effects.map(effect => effect.name)).toEqual(['Aggressive']);

    // Task B seeds the v2 source's stance mode from the active v1 stance effect.
    const c2 = sheet(2, setup);
    const { completed, report } = await v2Report(c2, 'Stance Fighter', 'action-shift', [['Aggressive']]);
    expect(report.lines).toEqual(lines);
    expect(completed.operations.filter(op => op.type === 'removeEffect'))
      .toEqual([expect.objectContaining({ id: 'old', key: 'Reliable', reason: 'mode changed' })]);
    expect(completed.state.actors[sheetContext(c2).actor].effects.map(effect => effect.key)).toEqual(['Aggressive']);
  });

  it('offers only known stances of the tier or below, like the v1 dialog', async () => {
    let offered: string[] = [];
    const c2 = sheet(2, c => { c.level = 1; });
    const ctx: RuntimeContext = { ...sheetContext(c2, { sources: sheetSources(c2).sources }), interactions: { choose: request => {
      offered = request.options.map(option => option.id);
      return CANCELLED;
    } } };
    const result = await runRule(ctx, v2Source(c2, 'Stance Fighter'), 'action-shift');
    expect(result.status).toBe('cancelled');
    // v1 chooseStance: catalog stances the character knows, of tier <= tierOf(level). Aggressive is tier 2.
    expect(offered).toEqual(['Favored', 'Reliable']);
  });

  it('refuses a shift without a known stance with v1\'s message and pays nothing', async () => {
    const c1 = sheet(1, c => { c.knownStances = []; });
    const [auto, action] = v1Action(c1, 'Stance Fighter', 'shift');
    expect(() => shiftStance(c1, key('Stance Fighter'), auto, action, 'Reliable')).toThrow('Choose a known stance from your tier or below.');
    expect(c1.resources!.focus).toBe(3);
    const c2 = sheet(2, c => { c.knownStances = []; });
    const { result } = await runV2(c2, 'Stance Fighter', 'action-shift');
    expect(result).toMatchObject({ status: 'failed', diagnostics: [expect.objectContaining({ message: 'Choose a known stance from your tier or below.' })] });
  });

  it('keeps the action blocker: Focus is required, and Flow State shifts for a Stress only with the feature', async () => {
    const c2 = sheet(2, c => { c.resources = { focus: 0 }; });
    const view = await sourceView(sheetContext(c2, { sources: sheetSources(c2).sources }), v2Source(c2, 'Stance Fighter'), { actor: c2.name });
    expect(view.actions.map(action => [action.text, action.blocker])).toEqual([['Shift stance (1 Focus)', 'Not enough Focus']]);

    const flow = (c: CharacterSheet) => c.features.push({ source: 'Subclass specialization', name: 'Flow State', text: '' });
    const c1 = sheet(1, flow);
    const [auto, action] = v1Action(c1, 'Stance Fighter', 'flow-shift');
    const lines = shiftStance(c1, key('Stance Fighter'), auto, action, 'Reliable');
    const c3 = sheet(2, flow);
    const { report } = await v2Report(c3, 'Stance Fighter', 'action-flow-shift', [['Reliable']]);
    expect(report).toEqual({ title: 'Stance Fighter', lines });
    expect(lines[0]).toMatch(/Stress/);
  });

  it('shows the active stance on the source row and reports entering it generically without explicit wording', async () => {
    const c2 = sheet(2, c => { c.level = 5; c.effects.push({ id: 'old', name: 'Reliable', kind: 'buff', until: 'scene', stance: true, source: 'Stance Fighter' }); });
    const source = v2Source(c2, 'Stance Fighter');
    expect(modeViews(sheetContext(c2), source)).toEqual([{ group: 'stance', mode: 'Reliable', label: 'Reliable' }]);
    const { completed, rule, ctx } = await v2Report(c2, 'Stance Fighter', 'action-shift', [['Aggressive']]);
    const generic = { ...rule, presentation: { ...rule.presentation, explicitReport: undefined } };
    expect(actionReport(ctx, source, generic, completed, { actor: c2.name }).lines)
      .toEqual(['spent 1 Focus', 'left Reliable', 'entered Aggressive', 'Shifted into Aggressive']);
  });
});

describe('F2 Otherworldly damage type choice in the damage dialog', () => {
  const setup = (c: CharacterSheet) => {
    c.level = 5;
    c.knownStances = ['Otherworldly'];
    c.hp = { slots: 6, total: 12, on: 0 };
    c.activeWeapons = [{ name: 'Fists', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: 'd8', hands: 1, tier: 1 }];
  };

  /** A sheet in the Otherworldly stance (unless `shift` is false): shifted by v1, or by the v2 run as the host stores it. */
  async function otherworldly(version: 1 | 2, shift = true): Promise<CharacterSheet> {
    const c = sheet(version, setup);
    if (!shift) return c;
    if (version === 1) {
      const [auto, action] = v1Action(c, 'Stance Fighter', 'shift');
      shiftStance(c, key('Stance Fighter'), auto, action, 'Otherworldly');
      return c;
    }
    const { completed, source } = await v2Report(c, 'Stance Fighter', 'action-shift', [['Otherworldly']]);
    const op = completed.operations.find(item => item.type === 'applyEffect')!;
    const { duration, ...definition } = op.effect as unknown as Effect;
    c.effects.push({ ...definition, id: String(op.id), until: duration, source: 'Stance Fighter', sourceKey: source.key } as unknown as ActiveEffect);
    c.automationState = { ...c.automationState!, sources: completed.state.sources };
    return c;
  }

  async function damageDialog(c: CharacterSheet) {
    const { body } = installFakeDom();
    const rolls: RollRequest[] = [];
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
      onLog: () => {}, supportsWeaponAutomation: () => true }) as unknown as FakeElement;
    await settle();
    await root.buttons('Equipment')[0].click();
    await root.querySelectorAll('button').filter(button => button.text().startsWith('Damage'))[0].click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const field = dialog.querySelectorAll('label').find(label => label.text().startsWith('Otherworldly: damage type'));
    const offered = !!field && !field.hidden;
    if (offered) {
      const select = dialog.querySelectorAll('select').find(item => item.ariaLabel === 'Otherworldly damage type')!;
      select.value = 'magic';
      await select.dispatch('change');
    }
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    return { offered, label: rolls[0]?.label, damageRules: rolls[0]?.damageRules };
  }

  it('offers the physical/magic choice while the stance is active, through v1 and through the v2 damage rules', async () => {
    const v1 = await damageDialog(await otherworldly(1));
    expect(v1).toMatchObject({ offered: true, label: 'Fists damage (magic)' });
    // The type-choice-only rules add no damage pool, so the roll carries no damage rules either.
    expect(await damageDialog(await otherworldly(2))).toEqual(v1);
    for (const version of [1, 2] as const)
      expect(await damageDialog(await otherworldly(version, false)), `v${version}`).toMatchObject({ offered: false, label: 'Fists damage' });
  });

  it('keeps the choice for a v1 Otherworldly stance effect without the flag (homebrew or saved before it) until task M', async () => {
    const c = await otherworldly(1);
    delete (c.effects[0] as { damageTypeChoice?: boolean }).damageTypeChoice;
    expect(await damageDialog(c)).toMatchObject({ offered: true, label: 'Fists damage (magic)' });
  });
});

describe('F2 refocus parity', () => {
  it.each([
    [2, [3, 5]],
    [1, [6]],
    [0, []],
    [-1, []],
  ])('sets Focus from Instinct %s d6 like v1', async (instinct, faces) => {
    const setup = (c: CharacterSheet) => { c.traits.find(t => t.name === 'Instinct')!.mod = instinct; c.resources = { focus: 4 }; };
    const c1 = sheet(1, setup);
    const [auto, action] = v1Action(c1, 'Focus', 'refocus');
    const queue = [...faces];
    const lines = refocus(c1, key('Focus'), auto, action, () => queue.shift()!);

    const c2 = sheet(2, setup);
    const { completed, report } = await v2Report(c2, 'Focus', 'action-refocus', [], faces);
    expect(report).toEqual({ title: 'Refocus', lines });
    expect(completed.operations).toContainEqual(expect.objectContaining({ type: 'change', operation: 'set', after: c1.resources!.focus }));
    expect(completed.operations).toContainEqual(expect.objectContaining({ type: 'use' }));
  });

  it('is once per rest in both versions', async () => {
    const c2 = sheet(2, c => { c.usage = { 'feat:Focus:action:refocus': { used: 1, per: 'rest' } }; });
    const view = await sourceView(sheetContext(c2, { sources: sheetSources(c2).sources }), v2Source(c2, 'Focus'), { actor: c2.name });
    expect(view.actions[0].blocker).toBeDefined();
    const c1 = sheet(1, c => { c.usage = { 'feat:Focus:action:refocus': { used: 1, per: 'rest' } }; });
    const [auto, action] = v1Action(c1, 'Focus', 'refocus');
    expect(() => refocus(c1, key('Focus'), auto, action, () => 1)).toThrow('Refocus is unavailable until your next rest.');
  });
});

describe('F2 reuse: a differently named stance feature', () => {
  /** A v1 source with other names, tiers, costs and trait stances runs through the same conversion and surfaces. */
  const kata: Automation = {
    resources: [{ id: 'focus', label: 'Focus', initial: 0, max: 4 }],
    actions: [{ id: 'flow', label: 'Change form', shiftStance: true, cost: { hope: 2 } }],
    stances: [
      { name: 'Crane', tier: 1, chooseTrait: true, effect: { name: 'Crane', kind: 'buff', text: 'Light on your feet.', modifiers: [{ stat: 'evasion', value: 2 }] } },
      { name: 'Tiger', tier: 3, effect: { name: 'Tiger', kind: 'buff', text: 'Strike hard.' } },
    ],
  };

  function kataSheet(version: 1 | 2): CharacterSheet {
    const c = emptyCharacter('Mei');
    c.mancer = { done: true };
    c.level = 5;
    c.hope.on = 4;
    c.features = [{ source: 'Class', name: 'Kata Master', text: '', automation: version === 1 ? structuredClone(kata) : v2(kata) }];
    c.knownStances = ['Crane', 'Tiger'];
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('shifts into a trait stance with its own cost and the source\'s name as the report title', async () => {
    const c1 = kataSheet(1);
    const auto = c1.features[0].automation!;
    const lines = shiftStance(c1, key('Kata Master'), auto, auto.actions![0], 'Crane', 'Presence');
    const c2 = kataSheet(2);
    const { report, completed, source, ctx } = await v2Report(c2, 'Kata Master', 'action-flow', [['Crane'], ['Presence']]);
    expect(report.lines).toEqual(lines);
    // v1 titles every shift "Stance Fighter"; v2 names the source, which is the same for the real feature.
    expect(report.title).toBe('Kata Master');
    const applied = completed.operations.find(op => op.type === 'applyEffect')!.effect as unknown as Effect;
    expect(withoutEnds(applied)).toEqual(withoutEnds(v1EffectAsV2(c1)));
    const after = { ...ctx, state: completed.state };
    expect(modeViews(after, source)).toEqual([{ group: 'stance', mode: 'Crane', label: 'Crane' }]);
  });

  it('converts the same v1 fields without any feature-specific code: the converted rule only names the data', () => {
    const converted = v2(kata) as unknown as V2Automation;
    const json = JSON.stringify(converted);
    expect(json).not.toMatch(/Stance Fighter|Brawler|Martial/);
    expect(converted.rules.find(rule => rule.id === 'stances')!.steps).toEqual([
      { type: 'state', id: 'knownStances', valueType: { array: 'string', maxItems: 1000 }, initial: [] }]);
  });
});
