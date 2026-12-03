// Task RD5: readers of the declarations character creation, level-up, the Demiplane import and the hands check read from a
// source's automation, whether it is v1 (`creation`, `ignoreWeaponBurden`, `stances`) or v2 (the `creation` and
// `ignoreWeaponBurden` steps of an unconditional passive rule, and the stance declaration below). They never run a rule.
import type { Automation as V2Automation, Step } from '../automation-v2/schema';
import type { Automation } from './engine';

type Creation = NonNullable<Automation['creation']>;
export type Stance = NonNullable<Automation['stances']>[number];

const isV2 = (automation: unknown): automation is V2Automation =>
  typeof automation === 'object' && automation !== null && Array.isArray((automation as { rules?: unknown }).rules);

/** The steps of a v2 automation's unconditional passive rules of the given type (declarations the sheet reads). */
function declarations<T extends Step['type']>(automation: V2Automation, type: T): Extract<Step, { type: T }>[] {
  return automation.rules.flatMap(rule => {
    if (!rule || rule.trigger?.type !== 'passive' || rule.condition !== undefined || !Array.isArray(rule.steps)) return [];
    return rule.steps.filter((step): step is Extract<Step, { type: T }> => !!step && step.type === type);
  });
}

/** What a source grants at character creation: v1 `creation`, or the v2 `creation` step. */
export function creationGrant(automation: unknown): Creation | undefined {
  if (typeof automation !== 'object' || automation === null) return undefined;
  if (!isV2(automation)) return (automation as Automation).creation;
  const step = declarations(automation, 'creation')[0];
  if (!step) return undefined;
  const { type: _type, ...grant } = step;
  return grant;
}

/** Whether a source makes weapon burden irrelevant: v1 `ignoreWeaponBurden`, or the v2 `ignoreWeaponBurden` step. */
export function ignoresBurden(automation: unknown): boolean {
  if (typeof automation !== 'object' || automation === null) return false;
  if (!isV2(automation)) return !!(automation as Automation).ignoreWeaponBurden;
  return declarations(automation, 'ignoreWeaponBurden').length > 0;
}

const TIER = /actor\.tier\s*>=\s*(\d+)/;
const warned = new WeakSet<object>();
/** A stance declaration that does not have the converter's shape is reported once, never silently read differently. */
function unrecognized(automation: object, message: string): void {
  if (warned.has(automation)) return;
  warned.add(automation);
  console.warn(`Automation v2 stance declaration not recognized: ${message}`);
}

/**
 * The martial stances a source declares. v1: `stances`. v2 (`Automation.stances` of the converter): the passive state
 * `knownStances` declares the list the sheet keeps; the stances are the options of the source's `choose` step `as: "stance"`
 * (in order; the tier is the `actor.tier >= N` of the option's condition, tier 1 without one), each with the `setMode` step of
 * group `stance` whose mode is the option ID (the stance effect), and a Damage bonus trait choice (`choose` as `trait`) in the
 * branch that shifts into it makes the stance `chooseTrait`. A source without the declaration has no stances.
 */
export function stanceCatalog(automation: unknown): Stance[] {
  if (typeof automation !== 'object' || automation === null) return [];
  if (!isV2(automation)) return (automation as Automation).stances ?? [];
  if (!declarations(automation, 'state').some(step => step.id === 'knownStances')) return [];
  const options: { id: string; tier: number }[] = [];
  const modes = new Map<string, { effect: Stance['effect']; chooseTrait: boolean }>();
  const walk = (steps: readonly Step[], traitChoice: boolean): void => {
    const here = traitChoice || steps.some(step => step.type === 'choose' && step.as === 'trait');
    for (const step of steps) {
      switch (step.type) {
        case 'choose':
          if (step.as === 'stance') for (const option of step.options ?? []) {
            // The flow shift of Stance Fighter offers the same stances as the shift: each stance is listed once.
            if (options.some(listed => listed.id === option.id)) continue;
            const condition = option.condition && typeof option.condition === 'object' ? option.condition.expr : '';
            const tier = TIER.exec(condition)?.[1];
            if (tier === undefined) unrecognized(automation, `the stance "${option.id}" has no "actor.tier >= N" condition, so it is read as tier 1`);
            options.push({ id: option.id, tier: Number(tier ?? 1) });
          }
          break;
        case 'setMode':
          if (step.group === 'stance' && !modes.has(step.mode))
            modes.set(step.mode, { effect: step.effect as unknown as Stance['effect'], chooseTrait: here });
          break;
        case 'branch': walk(step.then, here); walk(step.else ?? [], here); break;
        case 'forEach': walk(step.steps, here); break;
        default: break;
      }
    }
  };
  for (const rule of automation.rules) if (Array.isArray(rule?.steps)) walk(rule.steps, false);
  if (!options.length) unrecognized(automation, 'it declares knownStances but no choose step "stance" lists a stance');
  return options.flatMap(option => {
    const mode = modes.get(option.id);
    if (!mode) unrecognized(automation, `the stance "${option.id}" has no setMode step of group "stance", so it is not offered`);
    return mode ? [{ name: option.id, tier: option.tier, effect: mode.effect, ...mode.chooseTrait && { chooseTrait: true } }] : [];
  });
}
