// The transformation page of an active Beastform (or other transformation effect): its weapon and features.
import { el } from '../../../core/dom';
import { sharedText } from '../../text-catalog';
import { effectFeatures, isTransformationEffect, transformationLabel } from '../../engine';
import { isAutomation } from '../../../automation-v2/schema';
import type { SheetCtx } from '../context';
import { card, featureCard } from '../widgets';
import { share } from '../sharing';
import { actionRow } from '../automation-rows';
import { weaponSlot } from './equipment';

export function beastformPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const form = c.effects.find(isTransformationEffect)!;
  const drop = el('button', { type: 'button', class: 'small' }, sharedText('sheet.beastform.drop', { form: transformationLabel(c)! }));
  drop.addEventListener('click', () => { c.effects = c.effects.filter(e => e !== form); ctx.render(); });
  // A v2 form's features are nested sources of the effect; others are keyed by name.
  const rows = effectFeatures(form).map((f, i) => {
    const node = featureCard(f);
    const actions = actionRow(ctx, isAutomation(f.automation) ? `effect:${form.id}/feature:${i}` : `feat:${f.name}`, f.automation, f.name);
    if (actions) node.append(actions);
    // Posted as the sheet stores it (the host finds an effect's features on the sheet), without the displayed source.
    return share(ctx, node, { category: 'feature', item: form.features![i] });
  });
  return card(form.name, drop, ...(form.weapon ? [weaponSlot(ctx, form.weapon)] : []), ...rows);
}
