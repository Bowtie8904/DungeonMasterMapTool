// Task Z3: the sheet surface of automation v2 dice pools (`presentation.dicePools`, v1 `Automation.dicePool`). A pool's dice are
// effects of one key (the die effects a pool roll applies); each shows its saved binding `face`, and the die effect's own sheet
// action rules are its controls (spend for Hope, remove), run and committed like any v2 action.
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { automationKind } from '../automation-v2/catalog';
import type { Automation, Rule } from '../automation-v2/schema';
import { isSheetAction, ruleBlocker } from '../automation-v2/surfaces';
import { sourceInstances } from './automation-state';
import type { CharacterSheet } from './data';

type DicePool = NonNullable<NonNullable<Automation['presentation']>['dicePools']>[number];

/** One control of a pool die: a sheet action rule of the die effect (`texts.button`, else its label). */
/** `pending`: the blocker is not read yet (the control stays disabled until it is). */
export interface PoolDieAction { rule: Rule; text: string; label: string; title: string; blocker?: string; pending?: true }
export interface PoolDie { effectId: string; sourceKey: string; face: number; actions: PoolDieAction[] }
export interface PoolView { label: string; dice: PoolDie[] }

const presentationOf = (automation: unknown): DicePool[] =>
  automationKind(automation) === 'v2' ? (automation as Automation).presentation?.dicePools ?? [] : [];

/** The effect keys the sheet's v2 sources show as dice pools (their `presentation.dicePools`). */
export function dicePoolEffectKeys(c: CharacterSheet): Set<string> {
  return new Set(sourceInstances(c).flatMap(instance => instance.effect ? [] : presentationOf(instance.automation).map(pool => pool.effect)));
}

/**
 * Whether an effect is a pool die, left out of the effects page, its tab count and the effects panel alike: any v1 `dicePool` die (as
 * v1 hid them), or a v2 effect whose key a pool display of the sheet names.
 */
export function isPoolDie(effect: CharacterSheet['effects'][number], keys: ReadonlySet<string>): boolean {
  const key = (effect as { key?: unknown }).key;
  return !!effect.dicePool || typeof key === 'string' && keys.has(key);
}

/**
 * The face of a pool die: a v1 `dicePool` die's `counter.value`, or the saved binding a v2 pool display of the sheet names for an effect
 * of its key (the one-time data migration compares the two). Undefined for any other effect.
 */
export function poolDieFace(c: CharacterSheet, effect: CharacterSheet['effects'][number]): number | undefined {
  if (effect.dicePool !== undefined) return effect.counter?.value;
  const key = (effect as { key?: unknown }).key;
  if (typeof key !== 'string') return undefined;
  const pool = sourceInstances(c).flatMap(instance => instance.effect ? [] : presentationOf(instance.automation)).find(item => item.effect === key);
  const face = pool && (effect as { params?: Record<string, unknown> }).params?.[pool.face];
  return typeof face === 'number' ? face : undefined;
}

/** Whether the automation declares a v2 dice-pool display. */
export function hasDicePools(automation: unknown): boolean {
  return presentationOf(automation).length > 0;
}

/**
 * The dice-pool displays of a v2 source automation, read synchronously from the sheet: each pool's held die effects in effect order
 * (v1 adds them highest first), with the face each saved and the die effect's sheet actions, each marked `pending` until
 * {@link dicePoolViews} has read its blocker. A die whose automation the sheet cannot run shows no controls.
 */
export function dicePoolLayout(c: CharacterSheet, automation: unknown): PoolView[] {
  const pools = presentationOf(automation);
  if (!pools.length) return [];
  const sources = sheetSources(c).sources;
  return pools.map(pool => ({ label: pool.label, dice: c.effects.flatMap((effect): PoolDie[] => {
    if ((effect as { key?: unknown }).key !== pool.effect) return [];
    const face = (effect as { params?: Record<string, unknown> }).params?.[pool.face];
    if (typeof face !== 'number' || !Number.isFinite(face)) return [];
    const sourceKey = `effect:${effect.id}`;
    const source = sources.find(item => item.key === sourceKey);
    const actions = (source?.automation.rules.filter(isSheetAction) ?? []).map((rule): PoolDieAction => ({ rule,
      text: rule.texts?.button ?? rule.label ?? rule.id, label: rule.label ?? rule.id, title: rule.description ?? rule.label ?? rule.id,
      pending: true }));
    return [{ effectId: effect.id, sourceKey, face, actions }];
  }) }));
}

/** {@link dicePoolLayout} with each control's blocker read (a dry run of its rule, as the sheet's action buttons). */
export async function dicePoolViews(c: CharacterSheet, automation: unknown, fear = 0): Promise<PoolView[]> {
  const views = dicePoolLayout(c, automation);
  if (!views.length) return views;
  const sources = sheetSources(c).sources;
  const ctx = sheetContext(c, { sources, fear: { value: fear, max: 12 } });
  for (const view of views) for (const die of view.dice) {
    const source = sources.find(item => item.key === die.sourceKey)!;
    for (const action of die.actions) {
      const blocker = await ruleBlocker(ctx, source, action.rule);
      delete action.pending;
      if (blocker) action.blocker = blocker;
    }
  }
  return views;
}
