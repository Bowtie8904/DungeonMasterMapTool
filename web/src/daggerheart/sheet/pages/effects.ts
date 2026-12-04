// The Effects page: active effects with their modifiers, features and actions, and a form to add a manual effect.
import { signed } from '../../../core/util/format';
import { el } from '../../../core/dom';
import { randomId } from '../../../random-id';
import { ActiveEffect } from '../../engine';
import { effectFeatures, isTransformationEffect } from '../../engine';
import { dmEffectModifierTags, dmEffectUses } from '../../dm-effects';
import { isManualOverride, removeManualOverride } from '../../engine';
import { isAutomation } from '../../../automation-v2/schema';
import { isVitalityEffect, removeVitality } from '../../vitality';
import { isPermanentEffect, removePermanentEffect } from '../../permanent-effect';
import { rich } from '../../rich';
import { sharedText } from '../../text-catalog';
import { actorAutomationAvailable } from '../../copycat';
import { UNSUPPORTED_AUTOMATION, unsupportedEffectAutomation } from '../../../automation-v2/catalog';
import { GENERATED_WEAPON_EFFECT, generatedWeaponEffectModifiers } from '../../generated-weapon';
import { dicePoolEffectKeys, isPoolDie } from '../../dice-pool-v2';
import type { Automation } from '../../../automation-v2/schema';
import type { SheetCtx } from '../context';
import { card, featureCard, tag } from '../widgets';
import { actionRow } from '../automation-rows';

export function effectsPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const effectKindText = (e: ActiveEffect) => sharedText(e.kind === 'buff' ? 'effects.kind.buff' : 'effects.kind.debuff');
  const untilText = (e: ActiveEffect) => sharedText(isVitalityEffect(e) ? 'effects.until.permanent'
    : e.dmManaged && (!e.until || e.until === 'manual') ? 'effects.until.dm' : `effects.until.${e.until ?? 'manual'}`);
  const poolKeys = dicePoolEffectKeys(c);
  const rows = c.effects.filter(e => !isPoolDie(e, poolKeys)).map((e) => {
    const dismiss = el('button', { class: 'small', type: 'button' }, sharedText('effects.remove'));
    const manual = isManualOverride(e);
    // A Vitality effect and any v2 permanent effect are removed only in edit mode, which reverses their grants.
    const vitality = isVitalityEffect(e) || isPermanentEffect(e);
    const weaponBuff = e.id === GENERATED_WEAPON_EFFECT;
    const partyGrant = !!e.partyGrantFrom || !!e.earthAuraGrant;
    dismiss.disabled = !!e.dmManaged || !!e.lockedHp || partyGrant || weaponBuff || (manual || vitality) && !ctx.canEdit();
    if (e.dmManaged) dismiss.title = sharedText('effects.dismiss.dm');
    if (weaponBuff) dismiss.title = sharedText('effects.dismiss.weaponBuff', { weapon: e.source ?? sharedText('effects.dismiss.generatedWeapon') });
    if (manual && !ctx.canEdit()) dismiss.title = sharedText('effects.dismiss.manual');
    if (vitality && !ctx.canEdit()) dismiss.title = sharedText('effects.dismiss.vitality', { effect: e.name });
    // A party grant's copy says why by its grant's `dismiss` text.
    if (e.partyGrantDismiss) dismiss.title = e.partyGrantDismiss;
    if (e.lockedHp) dismiss.title = sharedText('effects.dismiss.lockedHp');
    dismiss.addEventListener('click', () => {
      if (e.dmManaged || weaponBuff || (manual || vitality) && !ctx.canEdit()) return;
      if (isPermanentEffect(e)) removePermanentEffect(c, e, ctx.canEdit());
      else if (vitality) removeVitality(c, e, ctx.canEdit());
      else if (manual) removeManualOverride(c, e);
      else c.effects.splice(c.effects.indexOf(e), 1);
      ctx.render();
    });
    const mods = [...generatedWeaponEffectModifiers(c, e).map(m => `${m.stat.replace('trait.', '')} ${signed(m.value)}`), ...dmEffectModifierTags(e)];
    const dmUses = dmEffectUses(c, e);
    return el(
      'div', { class: `feat${e.kind === 'buff' ? ' hope' : ''}`, style: e.kind === 'debuff' ? 'border-left:3px solid var(--hp, #c55)' : '' },
      el('div', { class: 'src' }, e.source
        ? sharedText('effects.lineFrom', { kind: effectKindText(e), until: untilText(e), source: manual ? sharedText('effects.fromEditMode') : e.source })
        : sharedText('effects.line', { kind: effectKindText(e), until: untilText(e) })),
      el('div', { class: 'ft' }, e.name, el('span', { style: 'float:right' }, dismiss)),
      rich(e.text),
      ...(dmUses
        ? [el('div', { class: 'badges' }, tag(sharedText('effects.dmUses', { remaining: dmUses.remaining, max: dmUses.max })),
          ...(dmUses.expires ? [tag(dmUses.expires)] : []))] : []),
      ...(mods.length ? [el('div', { class: 'badges' }, ...mods.map((m) => tag(m)))] : []),
      ...(isTransformationEffect(e) || !actorAutomationAvailable(e.sourceActorId) ? [] : effectFeatures(e)).map(f => {
        const node = featureCard(f);
        const actions = actionRow(ctx, `feat:${f.name}`, f.automation, f.name);
        if (actions) node.append(actions);
        return node;
      }),
      // An effect carries its actions in its own automation.
      ...(isAutomation((e as { automation?: Automation }).automation) && actorAutomationAvailable(e.sourceActorId)
        ? [actionRow(ctx, `effect:${e.id}`, (e as { automation?: Automation }).automation, e.name)].flatMap(row => row ? [row] : []) : []),
      // A stored effect in the version-1 format shows the notice, since none of its automation runs.
      ...(unsupportedEffectAutomation(e) ? [el('div', { class: 'error' }, `${e.name}: ${UNSUPPORTED_AUTOMATION}`)] : []),
    );
  });
  const name = el('input', { placeholder: sharedText('effects.add.namePlaceholder') });
  const kind = el('select', {}, el('option', { value: 'debuff' }, sharedText('effects.kind.debuff')), el('option', { value: 'buff' }, sharedText('effects.kind.buff')));
  const text = el('input', { placeholder: sharedText('effects.add.textPlaceholder') });
  const add = el('button', { class: 'small', type: 'button' }, sharedText('effects.add.button'));
  add.addEventListener('click', () => {
    if (!name.value.trim()) return;
    // A plain v2 effect instance: no automation, kept until it is dismissed.
    const effectName = name.value.trim();
    c.effects = c.effects.filter(effect => effect.dmManaged || effect.name !== effectName);
    c.effects.push({ id: `e${randomId()}`, key: effectName, name: effectName, kind: kind.value as 'buff' | 'debuff', stacking: 'replaceKey',
      text: text.value.trim(), until: 'manual', source: sharedText('sheet.effects.manualSource') } as unknown as ActiveEffect);
    ctx.render();
  });
  return el(
    'div', {},
    card(sharedText('effects.title'), el('span', { class: 'muted' }, sharedText('effects.subtitle')), ...(rows.length ? rows : [el('span', { class: 'muted' }, sharedText('effects.empty'))])),
    card(sharedText('effects.add.title'), null, el('div', { class: 'row', style: 'gap:6px;flex-wrap:wrap' }, name, kind, text, add)),
  );
}
