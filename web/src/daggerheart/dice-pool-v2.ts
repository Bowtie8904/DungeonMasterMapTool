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
export interface PoolDieAction { rule: Rule; text: string; label: string; title: string; blocker?: string }
export interface PoolDie { effectId: string; sourceKey: string; face: number; actions: PoolDieAction[] }
export interface PoolView { label: string; dice: PoolDie[] }

const presentationOf = (automation: unknown): DicePool[] =>
  automationKind(automation) === 'v2' ? (automation as Automation).presentation?.dicePools ?? [] : [];

/**
 * The dice pools the sheet's sources show: the effect keys of v2 pool displays, and `dicePool:<id>` for the pool of a v1 source. Their
 * dice are left out of the effects list, as v1's were.
 */
export function dicePoolEffectKeys(c: CharacterSheet): Set<string> {
  return new Set(sourceInstances(c).flatMap(instance => {
    if (instance.effect) return [];
    const v1 = (instance.automation as { dicePool?: { id?: unknown } } | undefined)?.dicePool?.id;
    return typeof v1 === 'string' ? [`dicePool:${v1}`] : presentationOf(instance.automation).map(pool => pool.effect);
  }));
}

/**
 * Whether an effect is a die of a pool the sheet shows: a v1 `dicePool` die of a v1 source's pool, or a v2 effect whose key a pool display
 * names. A held v1 die whose source is v2 now (before the one-time data migration converts it) stays in the effects list.
 */
export function isPoolDie(effect: CharacterSheet['effects'][number], keys: ReadonlySet<string>): boolean {
  const key = (effect as { key?: unknown }).key;
  return effect.dicePool ? keys.has(`dicePool:${effect.dicePool}`) : typeof key === 'string' && keys.has(key);
}

/** Whether the automation declares a v2 dice-pool display. */
export function hasDicePools(automation: unknown): boolean {
  return presentationOf(automation).length > 0;
}

/**
 * The dice-pool displays of a v2 source automation: each pool's held die effects in effect order (v1 adds them highest first), with
 * the face each saved and the die effect's sheet actions and their blockers. A die whose automation the sheet cannot run shows no
 * controls.
 */
export async function dicePoolViews(c: CharacterSheet, automation: unknown, fear = 0): Promise<PoolView[]> {
  const pools = presentationOf(automation);
  if (!pools.length) return [];
  const sources = sheetSources(c).sources;
  const ctx = sheetContext(c, { sources, fear: { value: fear, max: 12 } });
  const views: PoolView[] = [];
  for (const pool of pools) {
    const dice: PoolDie[] = [];
    for (const effect of c.effects) {
      if ((effect as { key?: unknown }).key !== pool.effect) continue;
      const face = (effect as { params?: Record<string, unknown> }).params?.[pool.face];
      if (typeof face !== 'number' || !Number.isFinite(face)) continue;
      const sourceKey = `effect:${effect.id}`;
      const source = sources.find(item => item.key === sourceKey);
      const actions: PoolDieAction[] = [];
      for (const rule of source?.automation.rules.filter(isSheetAction) ?? []) {
        const blocker = await ruleBlocker(ctx, source!, rule);
        actions.push({ rule, text: rule.texts?.button ?? rule.label ?? rule.id, label: rule.label ?? rule.id,
          title: rule.description ?? rule.label ?? rule.id, ...blocker && { blocker } });
      }
      dice.push({ effectId: effect.id, sourceKey, face, actions });
    }
    views.push({ label: pool.label, dice });
  }
  return views;
}
