// Step handlers the core resolves for the character: transform, borrowCard, moveCard, replaceAncestry, helpAlly and
// death-move actions.

import { sharedText } from '../daggerheart';
import { record, type RuntimeRecord, type RuntimeValue } from '../../evaluate';
import type { FormStep, Step } from '../../schema';
import { composeForm, transformedLine, type TransformChoice, type TransformRequest } from '../../transform';
import { type RuntimeSource, characterAncestry, formSteps, type Frame } from '../context';
import type { Execution } from '../execution';
import { applyDefinition } from './effects';
import { promptLabel } from './entities';
import { emitDeclaration } from './pipeline';
import { spendStep } from './resources';

/** The help the host gives an ally; the sheet's Help an Ally dialog names the ally in the commit (`ally`). */
export function helpAllyStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'helpAlly' }>, path: string): undefined {
  if (frame.depth !== 1) ex.fail(frame, path, 'context', 'helpAlly must be directly in an action rule');
  ex.emit({ type: 'helpAlly', source: frame.source.key, die: step.die, ...step.spellcastOnly && { spellcastOnly: true } });
  return undefined;
}

/** A death-move action's button opens the core death-move dialog (the sheet routes it there); it never runs. */
export function deathMoveStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'deathMove' }>, path: string): undefined {
  if (step.move !== undefined) ex.fail(frame, path, 'interaction', 'Use the Death move dialog to resolve this feature and its costs.');
  return emitDeclaration(ex, frame, step, path);
}

/**
 * The forms of `group` the character's active sources declare, in source order (v1 `beastformCatalog` reads every
 * feature's `beastforms`); the running source counts even when the caller did not list it.
 */
export function declaredForms(ex: Execution, from: RuntimeSource, group: string): FormStep[] {
  return ex.poolSources(from).filter(source => !source.inactive || source.key === from.key)
    .flatMap(source => formSteps(source.automation, 'form').filter(step => step.group === group));
}

/** The name of the first active source whose `formWaiver` of `group` lists `form`. */
export function formWaiver(ex: Execution, from: RuntimeSource, group: string, form: string): string | undefined {
  return ex.poolSources(from).find(source => !source.inactive
    && formSteps(source.automation, 'formWaiver').some(step => step.group === group && step.forms.includes(form)))?.name;
}

/**
 * V1's Beastform, Evolution and assume-Beastform actions (druid.ts `transformBeastform`, `assumeBeastform`). The player
 * picks a form (unless the step fixes one), the run pays the step's Stress (none while a waiver covers the form) plus a hybrid's
 * own, applies the composed form effect (its group replaces the previous form) and reports v1's lines.
 */
export async function transformStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'transform' }>, path: string): Promise<undefined> {
  const actor = ex.actorSnapshot(frame, ex.ctx.actor, path);
  const { label, group } = step;
  let catalog: FormStep[];
  if (step.catalog) {
    if (!ex.ctx.catalogForms) return ex.fail(frame, path, 'unavailable', `The class catalog's ${label} forms are not available here`);
    const served = await ex.ctx.catalogForms(group);
    catalog = structuredClone([...served]).filter(form => form.group === group);
  } else catalog = structuredClone(declaredForms(ex, frame.source, group));
  let choice: TransformChoice;
  if (step.form !== undefined) {
    const fixed = catalog.find(form => form.name === step.form);
    if (!fixed || fixed.evolved || fixed.hybrid)
      ex.fail(frame, `${path}/form`, 'unavailable', step.catalog ? `The class catalog has no ${step.form} ${label}.` : `No ${step.form} ${label} is available.`);
    choice = { form: step.form };
  } else {
    const request: TransformRequest = { prompt: promptLabel(frame), label, evolution: !!step.evolution, tier: actor.tier,
      forms: structuredClone(catalog) };
    const answer = await ex.answer(path, ex.provider(frame, 'transform', path)(request));
    if (typeof answer !== 'object' || answer === null || Array.isArray(answer) || typeof (answer as { form?: unknown }).form !== 'string')
      return ex.fail(frame, path, 'interaction', `Expected a ${label} choice`);
    choice = structuredClone(answer) as TransformChoice;
  }
  let composed: ReturnType<typeof composeForm>;
  try {
    composed = composeForm(catalog, choice, { group, label, tier: actor.tier, anyTier: step.form !== undefined,
      evolution: !!step.evolution, duration: step.duration });
  } catch (error) {
    return ex.fail(frame, path, 'interaction', error instanceof Error ? error.message : String(error));
  }
  // v1 waives the Beastform action's own Stress for a covered form; Evolution and a fixed form pay their costs as declared.
  const waiver = step.evolution || step.form !== undefined ? undefined : formWaiver(ex, frame.source, group, choice.form);
  const stress = (waiver ? 0 : step.stress ?? 0) + composed.stress;
  if (stress > 0) await spendStep(ex, frame, { type: 'spend', resource: { track: 'stress' }, amount: stress }, path);
  applyDefinition(ex, frame, composed.effect, ex.ctx.actor, `${path}/form`);
  const lines = [...waiver ? [`${waiver}: no Stress marked for this ${label}.`] : [],
    transformedLine(composed.effect, label, { ...step.form !== undefined && { fixed: step.form, duration: step.duration },
      ...step.evolution && { trait: choice.trait } })];
  for (const text of lines) {
    ex.reports.push(text);
    ex.emit({ type: 'report', source: frame.source.key, text });
  }
  return undefined;
}

/**
 * The player picks a card to borrow; the run emits the closed operation naming the lending character, the card and its
 * level, which the host checks against its own data and answers with a copy of its catalog card. Binds `{name, level, from}`.
 */
export async function borrowCardStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'borrowCard' }>, path: string): Promise<RuntimeRecord> {
  const answer = await ex.answer(path, ex.provider(frame, 'borrowCard', path)({ prompt: step.prompt, maxLevel: step.maxLevel }));
  const text = (value: unknown, limit: number): value is string => typeof value === 'string' && value.length >= 1 && value.length <= limit;
  if (typeof answer !== 'object' || answer === null || !text(answer.actor, 200) || !text(answer.from, 240) || !text(answer.name, 240)
      || !Number.isInteger(answer.level) || answer.level < 1 || answer.level > step.maxLevel)
    ex.fail(frame, path, 'interaction', `Expected a card of level 1 to ${step.maxLevel} and the character that lends it`);
  ex.emit({ type: 'borrowCard', source: frame.source.key, actor: answer.actor, card: answer.name, level: answer.level, maxLevel: step.maxLevel });
  return record({ name: answer.name, level: answer.level, from: answer.from });
}

/**
 * A card moves between the loadout and the vault. The player's pick (a `choose` interaction over the cards the step
 * computes) or the source's own card is named in the emitted operation by name and position, which the host checks against the
 * saved sheet; the step binds the card that went to the vault.
 */
export async function moveCardStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'moveCard' }>, path: string): Promise<RuntimeValue> {
  const zones = ex.ctx.queries.cards?.({ key: frame.source.key, kind: frame.source.kind, name: frame.source.name });
  if (!zones) ex.fail(frame, path, 'unavailable', 'The character\'s cards are not available to this workflow');
  const own = zones.loadout.findIndex(card => card.own);
  const summary = (card: { name: string; level: number; domain: string }) =>
    record({ name: card.name, level: card.level, domain: card.domain });
  const pick = async (cards: readonly { name: string; level: number; domain: string }[], eligible: (index: number) => boolean,
    prompt: string, empty: string): Promise<number> => {
    const options = cards.flatMap((card, index) => eligible(index)
      ? [{ id: String(index), label: `${card.name} (level ${card.level}, ${card.domain})` }] : []);
    if (!options.length) ex.fail(frame, path, 'unavailable', empty);
    const answer = await ex.answer(path, ex.provider(frame, 'choose', path)({ prompt, options, min: 1, max: 1 }));
    return Number(ex.selection(frame, answer, options.map(option => option.id), 1, 1, path)[0]);
  };
  if (step.operation === 'swap') {
    if (zones.fixed) ex.fail(frame, path, 'unavailable', sharedText('blocked.loadoutFixed'));
    if (own < 0) ex.fail(frame, path, 'reference', 'This card is no longer in your active loadout.');
    const take = await pick(zones.vault, index => !zones.vault[index].permanent, step.prompt!, sharedText('blocked.vaultEmpty'));
    const out = zones.loadout[own];
    ex.emit({ type: 'moveCard', source: frame.source.key, operation: 'swap', card: out.name, at: own,
      take: zones.vault[take].name, takeAt: take });
    return summary(out);
  }
  let index = own;
  if (step.prompt !== undefined) {
    index = await pick(zones.loadout, () => true, step.prompt, 'No cards in your active loadout.');
  } else if (own < 0) ex.fail(frame, path, 'reference', 'This card is no longer in your active loadout.');
  const card = zones.loadout[index];
  ex.emit({ type: 'moveCard', source: frame.source.key, operation: 'vault', card: card.name, at: index,
    ...step.prompt === undefined && { own: true }, ...step.permanent && { permanent: true }, ...step.locked && { locked: true } });
  return summary(card);
}

/**
 * The core-owned ancestry replacement. The served catalog must offer the feature for the ancestry
 * (`ancestryFeatures`, v1's "Choose a valid ancestry and feature."); the operation also names the ancestry and the kept feature the
 * character had (`from`), which the host checks against the saved sheet before it replaces the heritage rows. Once per run.
 */
export async function replaceAncestryStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'replaceAncestry' }>, path: string): Promise<undefined> {
  const ancestry = ex.value(frame, step.ancestry, `${path}/ancestry`, 'string') as string;
  const feature = ex.value(frame, step.feature, `${path}/feature`, 'string') as string;
  const features = ex.ctx.queries.ancestryFeatures?.(ancestry);
  if (!features) ex.fail(frame, path, 'unavailable', 'The ancestry catalog is not available to this workflow');
  if (!features.includes(feature)) ex.fail(frame, path, 'value', 'Choose a valid ancestry and feature.');
  if (ex.operations.some(op => op.type === 'replaceAncestry')) ex.fail(frame, path, 'context', 'A workflow replaces the ancestry once');
  const c = ex.ctx.character;
  ex.emit({ type: 'replaceAncestry', source: frame.source.key, ancestry, feature,
    from: { ancestry: characterAncestry(c), ...c.ancestryFeature !== undefined && { feature: c.ancestryFeature } } });
  return undefined;
}
