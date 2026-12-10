// The Equipment page: equipped weapons and armor with their attack and damage rolls, attachments, and the carried
// equipment table.
import { signed } from '../../../core/util/format';
import { sharedText } from '../../text-catalog';
import { el, setDisabledReason } from '../../../core/dom';
import { choiceField } from '../../../core/choice';
import { gameChoice } from '../../game-choice';
import { noticeDialog } from '../../../dialogs';
import { Armor, TRAIT_ORDER, UNARMED_TRAITS, Weapon, handsUsed, ignoresWeaponBurden, isSourceWeapon, isUnarmedWeapon } from '../../data';
import { activeWeapons, damageExpression, derivedStats, traitTotal } from '../../engine';
import { rollSourceFor } from '../../roll-source';
import { canThrow, thrownWeapon, weaponAttackBlocker, weaponProfiles, weaponWithProfile } from '../../engine';
import { detachItem } from '../../attachments';
import { companionAvailable } from '../../companion';
import { rich } from '../../rich';
import { formatActionReport } from '../../action-summary';
import { actorAutomationAvailable } from '../../copycat';
import { setSourceState } from '../sheet-actions';
import { generatedWeaponTraitChoice, syncGeneratedWeapon } from '../../generated-weapon';
import type { Automation } from '../../../automation/schema';
import type { SheetCtx } from '../context';
import { card } from '../widgets';
import { carriedGearRow, gearTable } from '../inventory-rows';

export { featureCell } from '../inventory-rows';
import { share } from '../sharing';
import { quickEntry } from '../quick-entry';
import { actionRow } from '../automation-rows';
import { inventorySearch } from '../search';
import { iconButton } from '../../../icons';

export function weaponSlot(ctx: SheetCtx, w: Weapon, quick = false): HTMLElement {
  const { c, opts } = ctx;
  const companion = w.generated === 'companion';
  const attackButton = (weapon: Weapon) => {
    const mod = traitTotal(c, weapon.trait);
    const attack = el('button', { class: 'primary small', type: 'button' }, sharedText('sheet.equip.attack', { modifier: signed(mod) }));
    setDisabledReason(attack, weaponAttackBlocker(c, weapon) || (companion && !companionAvailable(c) ? sharedText('companion.unavailable') : undefined));
    attack.addEventListener('click', () => ctx.rolls.duality(weapon.profile ? sharedText('sheet.equip.attackRollProfile', { weapon: weapon.name, profile: weapon.profile, trait: weapon.trait })
      : sharedText('sheet.equip.attackRoll', { weapon: weapon.name, trait: weapon.trait }), weapon.trait, [...(companion ? ['companion', 'spellcast'] : []), 'attack', `trait:${weapon.trait}`], weapon));
    return attack;
  };
  const actions = actionRow(ctx, `weapon:${w.name}`, w.automation, w.feature?.name ?? w.name);
  // The host's Unloaded effect of a reloading weapon (an automation effect instance): its Reload action sits beside the attack.
  const unloaded = c.effects.find(e => e.unloadedWeapon === w.name && actorAutomationAvailable(e.sourceActorId));
  const reload = unloaded ? actionRow(ctx, `effect:${unloaded.id}`, (unloaded as { automation?: Automation }).automation, unloaded.name) : null;
  // A source-granted weapon's trait choice: the granting source's declared state.
  const choice = isSourceWeapon(w) ? generatedWeaponTraitChoice(c) : undefined;
  const sourceTraitChoice = choice ? gameChoice({ label: `${w.name} trait`, options: TRAIT_ORDER.map(name => ({ id: name, label: name })), value: [w.trait],
    onChange: ([trait]) => {
      sourceTraitChoice!.disabled = true;
      void setSourceState(c, ctx.v2, choice.automation, choice.state, trait).then(async message => {
        if (message) await noticeDialog(message, `${w.name} trait`);
        ctx.render();
      }, async (error: Error) => { await noticeDialog(error.message, `${w.name} trait`); ctx.render(); });
    } }) : undefined;
  // The default unarmed attack's trait: Strength or Finesse, saved on the sheet.
  const unarmedChoice = !sourceTraitChoice && isUnarmedWeapon(w) ? gameChoice({ label: `${w.name} trait`,
    options: UNARMED_TRAITS.map(name => ({ id: name, label: name })), value: [w.trait],
    onChange: ([trait]) => {
      c.unarmedTrait = UNARMED_TRAITS.find(name => name === trait);
      syncGeneratedWeapon(c);
      ctx.render();
    } }) : undefined;
  const traitChoice = sourceTraitChoice ?? unarmedChoice;
  if (traitChoice) traitChoice.disabled = opts.readOnly?.() === true;
  // The weapon's rolls (equipped card and Quick Access): one roll row per attack mode (the weapon itself, then each alternate profile), each with a joined
  // Attack | Damage pair; a blocking state strip (Unloaded) above the rows; the feature, its actions and attachments below.
  const damageButton = (weapon: Weapon) => {
    // The dice as rolled: one die per point of Proficiency unless the weapon's dice count is fixed (the roll's own formula).
    const dice = damageExpression(weapon.damage, derivedStats(c).proficiency, { value: 0, dice: [], names: [], contributions: [] }, undefined, weapon.fixedDice);
    const label = sharedText('sheet.equip.damageTitle', { damage: dice, type: weapon.damageType });
    const button = el('button', { class: `weapon-damage ${weapon.damageType}`, type: 'button', title: label }, dice, ' ', el('small', {}, weapon.damageType));
    button.setAttribute('aria-label', label);
    setDisabledReason(button, companion && !companionAvailable(c) ? sharedText('companion.unavailable') : undefined, label);
    button.addEventListener('click', () => ctx.rolls.weaponDamage(weapon));
    return button;
  };
  const rollRow = (weapon: Weapon, label?: string) => {
    const attackRoll = attackButton(weapon);
    attackRoll.className = 'weapon-attack';
    return el('div', { class: 'gear-roll' },
      el('div', { class: 'gear-roll-info' }, ...(label ? [el('span', { class: 'gear-roll-label' }, label)] : []),
        el('span', { class: 'gear-stats' }, el('span', {}, weapon.trait), el('span', {}, weapon.range))),
      el('div', { class: 'gear-roll-attack' }, attackRoll),
      el('div', { class: 'gear-roll-damage' }, damageButton(weapon)));
  };
  // The SRD throwing rule (`weapon.throwable`): a Throw attack with Finesse within Very Close range after the weapon's own
  // attacks. Its damage is the weapon's usual Damage button (the chat card's after the throw); sending the attack unequips it.
  const throwRow = () => {
    const thrown = thrownWeapon(w);
    const mod = traitTotal(c, thrown.trait);
    const button = el('button', { class: 'weapon-attack weapon-throw', type: 'button' }, sharedText('sheet.equip.throw', { modifier: signed(mod) }));
    setDisabledReason(button, weaponAttackBlocker(c, thrown));
    button.addEventListener('click', () => ctx.rolls.duality(sharedText('sheet.equip.throwRoll', { weapon: w.name, trait: thrown.trait }), thrown.trait,
      ['attack', `trait:${thrown.trait}`], thrown, undefined, undefined, undefined, () => unequipWeapon(ctx, w)));
    return el('div', { class: 'gear-roll gear-roll-throw' },
      el('div', { class: 'gear-roll-info' }, el('span', { class: 'gear-roll-label' }, sharedText('sheet.equip.thrownLabel')),
        el('span', { class: 'gear-stats' }, el('span', {}, thrown.trait), el('span', {}, thrown.range))),
      el('div', { class: 'gear-roll-attack' }, button),
      el('div', { class: 'gear-roll-damage' }));
  };
  const alternates = weaponProfiles(w);
  const rolls = el('div', { class: 'gear-rolls' },
    rollRow(w, alternates.length ? sharedText('sheet.equip.profileDefault') : undefined),
    ...alternates.map(profile => rollRow(weaponWithProfile(w, profile.label), profile.label)),
    ...(canThrow(w) ? [throwRow()] : []));
  const state = unloaded && reload
    ? [el('div', { class: 'gear-state' }, el('b', {}, unloaded.name), el('div', { class: 'inventory-controls' }, reload))]
    : [];
  const meta = el('div', { class: 'gear-meta' }, el('span', {}, w.slot),
    el('span', {}, sharedText(w.hands === 2 ? 'sheet.equip.twoHanded' : 'sheet.equip.oneHanded')), el('span', {}, sharedText('sheet.equip.tier', { tier: w.tier })));
  // The Quick Access entry: the same meta line, state strip and roll rows; the feature text folds into the expandable description.
  if (quick) return quickEntry(ctx, 'weapon', w, meta,
    [...(w.feature ? [el('b', {}, w.feature.name), rich(w.feature.text)] : []),
      ...(w.attachments ?? []).map(attachment => el('p', {}, sharedText('sheet.equip.attached', { item: attachment.item.name })))],
    [...(traitChoice ? [choiceField(sharedText('sheet.equip.attackTrait'), traitChoice, 'gear-trait')] : []),
      ...state, rolls, ...(actions ? [el('div', { class: 'inventory-controls' }, actions)] : [])]);
  const body = gearBody(ctx, w, w.feature, actions, traitChoice ? [choiceField(sharedText('sheet.equip.attackTrait'), traitChoice, 'gear-trait')] : []);
  const head = el('div', { class: 'top gear-head' }, el('div', { class: 'gear-title' }, el('span', { class: 'nm' }, w.name), meta));
  const node = share(ctx, el('div', { class: 'slot equipped' }, head,
    ...state, rolls, ...(body ? [body] : []),
  ), { category: 'weapon', item: w });
  if (!w.generated) appendUnequip(head, w.name, () => unequipWeapon(ctx, w));
  return node;
}

/**
 * Moves an equipped weapon to carried equipment (its Unequip icon, a throw once the attack is sent). The row is matched by
 * object, else by instance ID (the sheet may have been reloaded while the roll dialog was open); a weapon no longer equipped is
 * left alone.
 */
function unequipWeapon(ctx: SheetCtx, w: Weapon): void {
  const { c } = ctx;
  const same = c.activeWeapons.indexOf(w);
  const index = same >= 0 ? same : w.instanceId ? c.activeWeapons.findIndex(x => x.instanceId === w.instanceId) : -1;
  if (index < 0) return;
  w = c.activeWeapons[index];
  c.activeWeapons.splice(index, 1);
  c.carriedWeapons.push(w);
  ctx.render();
}

/** The lower part of an equipped card: extra controls, the feature with its actions on the title line, and attachments. */
function gearBody(ctx: SheetCtx, gear: Weapon | Armor, feature: { name: string; text: string } | undefined, actions: HTMLElement | null, extra: HTMLElement[] = []): HTMLElement | null {
  const attachments = attachmentControls(ctx, gear);
  if (!feature && !actions && !attachments && !extra.length) return null;
  const titleLine = feature || actions
    ? [el('div', { class: 'gear-feature-line' }, el('span', { class: 'gear-feature-name' }, feature?.name ?? ''),
        ...(actions ? [el('div', { class: 'inventory-controls' }, actions)] : []))]
    : [];
  return el('div', { class: 'gear-body' }, ...extra, ...titleLine, ...(feature ? [rich(feature.text)] : []), ...(attachments ? [attachments] : []));
}

/** The Unequip icon on an equipped card's header, after the favorite and post-to-chat icons. */
function appendUnequip(head: HTMLElement, name: string, unequip: () => void): void {
  const button = iconButton('unequip', sharedText('sheet.equip.unequipTitle', { item: name }), unequip);
  button.classList.add('share-icon', 'unequip-button');
  head.append(el('span', { class: 'gear-tools-divider' }), button);
}

export function equipPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const used = handsUsed(c);
  const hands = ignoresWeaponBurden(c)
    ? el('span', { class: 'right hands muted' }, sharedText('sheet.equip.burdenIgnored'))
    : el('span', { class: 'right hands', title: sharedText('sheet.equip.burdenTitle') }, el('span', { class: 'muted' }, sharedText('sheet.equip.hands')), el('span', { class: `hand${used >= 1 ? ' on' : ''}` }), el('span', { class: `hand${used >= 2 ? ' on' : ''}` }), el('span', { class: 'muted' }, `${used} / 2`));
  const weapons = el('div', { class: 'card' }, el('h3', {}, sharedText('sheet.equip.activeWeapons'), hands));
  const primary = activeWeapons(c).find((w) => w.slot === 'Primary');
  const secondary = activeWeapons(c).find((w) => w.slot === 'Secondary');
  const emptySlot = (name: string) => el('div', { class: 'slot empty' }, el('div', { class: 'top' }, el('span', { class: 'cat' }, name), el('span', { class: 'nm', style: 'font-weight:400' }, sharedText('sheet.equip.emptySlot'))));
  weapons.append(primary ? weaponSlot(ctx, primary) : emptySlot('Primary'));
  if (secondary) weapons.append(weaponSlot(ctx, secondary));
  else if (used < 2) weapons.append(emptySlot('Secondary'));

  const armorBody: Array<Node | string> = [];
  if (c.activeArmor) {
    const a = c.activeArmor;
    const actions = actionRow(ctx, `armor:${a.name}`, a.automation, a.feature?.name ?? a.name);
    // What this piece contributes: its armor score and base thresholds (the sheet's damage track adds the level).
    const chip = (value: string, label: string, title?: string) => el('span', { class: 'gear-chip', ...(title ? { title } : {}) }, el('b', {}, value), label);
    const contributes = el('div', { class: 'gear-chips' }, chip(String(a.score), sharedText('sheet.equip.armorScore')),
      ...(a.major !== undefined && a.severe !== undefined ? [chip(`${a.major} / ${a.severe}`, sharedText('sheet.equip.baseThresholds'), sharedText('sheet.equip.baseThresholdsTitle'))] : []),
      el('span', { class: 'gear-chip' }, sharedText('sheet.equip.tier', { tier: a.tier })));
    const body = gearBody(ctx, a, a.feature, actions);
    const head = el('div', { class: 'top gear-head' }, el('div', { class: 'gear-title' }, el('span', { class: 'nm' }, a.name), contributes));
    const node = share(ctx, el('div', { class: 'slot equipped' }, head,
      ...(body ? [body] : [])), { category: 'armor', item: a });
    appendUnequip(head, a.name, () => { c.carriedArmor.push(a); c.activeArmor = undefined; ctx.render(); });
    armorBody.push(node);
  } else {
    armorBody.push(el('div', { class: 'slot empty' }, sharedText('sheet.equip.noArmor')));
  }

  const rows: HTMLElement[] = [];
  const equipBtn = (fn: () => void) => { const b = el('button', { class: 'small', type: 'button' }, sharedText('sheet.equip.equip')); b.addEventListener('click', fn); return b; };
  for (const w of c.carriedWeapons) {
    rows.push(share(ctx, carriedGearRow({ category: 'weapon', item: w }, attachmentList(ctx, w), [equipBtn(() => equipWeapon(ctx, w))]), { category: 'weapon', item: w }, true));
  }
  for (const a of c.carriedArmor) {
    rows.push(share(ctx, carriedGearRow({ category: 'armor', item: a }, attachmentList(ctx, a), [equipBtn(() => equipArmor(ctx, a))]), { category: 'armor', item: a }, true));
  }
  const table = gearTable(rows, sharedText('sheet.equip.column.actions'));
  const entries = [...c.carriedWeapons, ...c.carriedArmor];
  const search = inventorySearch(ctx, 'equipment', rows.map((node, i) => ({ node, text: `${entries[i].name} ${entries[i].feature?.name ?? ''} ${entries[i].feature?.text ?? ''}` })));
  return el('div', {}, el('div', { class: 'eq-top' }, weapons, card(sharedText('sheet.equip.activeArmor'), null, ...armorBody)), el('div', { class: 'card', style: 'margin-top:14px' }, el('h3', {}, sharedText('sheet.equip.carried'), search.input), rows.length ? table : el('span', { class: 'muted' }, sharedText('sheet.equip.nothingCarried')), search.none));
}

export function equipWeapon(ctx: SheetCtx, w: Weapon): void {
  const { c } = ctx;
  // a two-handed weapon replaces everything; otherwise make room for it
  c.activeWeapons = c.activeWeapons.filter(x => !x.generated);
  if (ignoresWeaponBurden(c)) {
    c.carriedWeapons.push(...c.activeWeapons.filter(x => x.slot === w.slot));
    c.activeWeapons = c.activeWeapons.filter(x => x.slot !== w.slot);
  } else if (w.hands === 2) c.carriedWeapons.push(...c.activeWeapons.splice(0));
  else {
    c.carriedWeapons.push(...c.activeWeapons.filter((x) => x.hands === 2 || x.slot === w.slot));
    c.activeWeapons = c.activeWeapons.filter((x) => x.hands !== 2 && x.slot !== w.slot);
  }
  c.carriedWeapons.splice(c.carriedWeapons.indexOf(w), 1);
  c.activeWeapons.push(w);
  ctx.render();
}

export function equipArmor(ctx: SheetCtx, a: Armor): void {
  const { c } = ctx;
  if (c.activeArmor) c.carriedArmor.push(c.activeArmor);
  c.carriedArmor.splice(c.carriedArmor.indexOf(a), 1);
  c.activeArmor = a;
  ctx.render();
}

/** The attachment chips of a carried row, when there are any. */
function attachmentList(ctx: SheetCtx, gear: Weapon | Armor): HTMLElement[] {
  const controls = attachmentControls(ctx, gear);
  return controls ? [controls] : [];
}

/** Attachment chips with Detach buttons, shown on weapon and armor cards. */
export function attachmentControls(ctx: SheetCtx, gear: Weapon | Armor): HTMLElement | null {
  const { c, opts } = ctx;
  if (!gear.attachments?.length) return null;
  return el('div', { class: 'badges gear-attachments' }, ...gear.attachments.map((attachment, index) => {
    const detach = el('button', { class: 'small', type: 'button', title: sharedText('sheet.equip.detachTitle', { item: attachment.item.name }) }, sharedText('sheet.equip.detach'));
    detach.disabled = !!opts.readOnly?.();
    detach.addEventListener('click', () => {
      try {
        const lines = detachItem(c, gear, index);
        opts.onLog?.(formatActionReport({ title: sharedText('sheet.equip.detachReport', { item: attachment.item.name }), character: c.name, lines }), rollSourceFor(c, `item:${attachment.item.name}`));
        ctx.render();
      } catch (e) { opts.onLog?.((e as Error).message); }
    });
    return el('span', { class: 'tag' }, sharedText('sheet.equip.attached', { item: attachment.item.name }), detach);
  }));
}
