// The Equipment page: equipped weapons and armor with their attack and damage rolls, attachments, and the carried
// equipment table.
import { signed } from '../../../core/util/format';
import { el } from '../../../core/dom';
import { noticeDialog } from '../../../dialogs';
import { Armor, TRAIT_ORDER, Weapon, handsUsed, ignoresWeaponBurden, isSourceWeapon } from '../../data';
import { activeWeapons, traitTotal } from '../../engine';
import { gradedItemName, tierGrade } from '../../inventory-grade';
import { rollSourceFor } from '../../roll-source';
import { weaponAttackBlocker, weaponProfiles, weaponWithProfile } from '../../engine';
import { detachItem } from '../../attachments';
import { companionAvailable } from '../../companion';
import { inline, rich } from '../../rich';
import { formatActionReport } from '../../action-summary';
import { actorAutomationAvailable } from '../../copycat';
import { v2SetState } from '../sheet-actions';
import { generatedWeaponTraitChoice } from '../../generated-weapon';
import type { Automation } from '../../../automation-v2/schema';
import type { SheetCtx } from '../context';
import { armorBadges, card, weaponBadges } from '../widgets';
import { share } from '../sharing';
import { quickEntry } from '../quick-entry';
import { actionRow } from '../automation-rows';
import { inventorySearch } from '../search';

export function weaponSlot(ctx: SheetCtx, w: Weapon, quick = false): HTMLElement {
  const { c, opts } = ctx;
  const companion = w.generated === 'companion';
  const attackButton = (weapon: Weapon) => {
    const mod = traitTotal(c, weapon.trait);
    const attack = el('button', { class: 'primary small', type: 'button' }, `Attack ${signed(mod)}`);
    const blocked = weaponAttackBlocker(c, weapon);
    attack.disabled = companion && !companionAvailable(c) || !!blocked;
    if (blocked) attack.title = blocked;
    attack.addEventListener('click', () => ctx.rolls.duality(`Attack - ${weapon.name}${weapon.profile ? ` (${weapon.profile}, ${weapon.trait})` : ` (${weapon.trait})`}`, weapon.trait, [...(companion ? ['companion', 'spellcast'] : []), 'attack', `trait:${weapon.trait}`], weapon));
    return attack;
  };
  const attack = attackButton(w);
  const dmg = el('button', { class: 'small', type: 'button' }, 'Damage');
  dmg.disabled = companion && !companionAvailable(c);
  dmg.addEventListener('click', () => ctx.rolls.weaponDamage(w));
  const profiles = weaponProfiles(w).map(profile => {
    const alternate = weaponWithProfile(w, profile.label);
    const damage = el('button', { class: 'small', type: 'button' }, 'Damage');
    damage.addEventListener('click', () => ctx.rolls.weaponDamage(alternate));
    return el('div', { class: 'weapon-profile' },
      el('span', { class: 'muted' }, `${profile.label}: ${alternate.trait}, ${alternate.range}, ${alternate.damage}${alternate.damageType === 'magic' ? ' magic' : ' phy'}`),
      el('div', { class: 'inventory-controls' }, attackButton(alternate), damage));
  });
  const unequip = el('button', { class: 'small', type: 'button' }, 'Unequip');
  unequip.hidden = !!w.generated;
  unequip.addEventListener('click', () => { c.activeWeapons.splice(c.activeWeapons.indexOf(w), 1); c.carriedWeapons.push(w); ctx.render(); });
  const actions = actionRow(ctx, `weapon:${w.name}`, w.automation, w.feature?.name ?? w.name);
  // The host's Unloaded effect of a reloading weapon (a v2 instance): its Reload action sits beside the attack.
  const unloaded = c.effects.find(e => e.unloadedWeapon === w.name && actorAutomationAvailable(e.sourceActorId));
  const reload = unloaded ? actionRow(ctx, `effect:${unloaded.id}`, (unloaded as { automation?: Automation }).automation, unloaded.name) : null;
  // A source-granted weapon's trait choice: the granting v2 source's declared state.
  const choice = isSourceWeapon(w) ? generatedWeaponTraitChoice(c) : undefined;
  const traitChoice = choice ? el('select', { ariaLabel: `${w.name} trait` }, ...TRAIT_ORDER.map(name => el('option', { value: name }, name))) : undefined;
  if (traitChoice && choice) {
    traitChoice.value = w.trait;
    traitChoice.disabled = opts.readOnly?.() === true;
    traitChoice.addEventListener('change', () => {
      traitChoice.disabled = true;
      void v2SetState(c, ctx.v2, choice.automation, choice.state, traitChoice.value).then(async message => {
        if (message) await noticeDialog(message, `${w.name} trait`);
        ctx.render();
      }, async (error: Error) => { await noticeDialog(error.message, `${w.name} trait`); ctx.render(); });
    });
  }
  if (quick) return quickEntry(ctx, 'weapon', w, weaponBadges(w),
    [...(w.feature ? [el('b', {}, w.feature.name), rich(w.feature.text)] : []),
      ...(w.attachments ?? []).map(attachment => el('p', {}, `Attached: ${attachment.item.name}`))],
    [...(traitChoice ? [el('label', {}, 'Attack trait', traitChoice)] : []),
      el('div', { class: 'inventory-controls' }, attack, dmg, ...(reload ? [reload] : []), ...(actions ? [actions] : [])), ...profiles]);
  return share(ctx, el(
    'div', { class: 'slot' },
    el('div', { class: 'top' }, el('span', { class: 'cat' }, w.slot), el('span', { class: 'nm' }, w.name)),
    weaponBadges(w),
    ...(traitChoice ? [el('label', {}, 'Attack trait', traitChoice)] : []),
    ...(w.feature ? [el('div', { class: 'feat', style: 'margin-top:6px' }, el('div', { class: 'ft' }, w.feature.name), rich(w.feature.text))] : []),
    ...(attachmentControls(ctx, w) ? [attachmentControls(ctx, w)!] : []),
    el('div', { class: 'inventory-controls' }, attack, dmg, ...(reload ? [reload] : []), ...(actions ? [actions] : []), unequip),
    ...profiles,
  ), { category: 'weapon', item: w });
}

export function equipPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const used = handsUsed(c);
  const hands = ignoresWeaponBurden(c)
    ? el('span', { class: 'right hands muted' }, 'Weapon burden ignored')
    : el('span', { class: 'right hands', title: 'Max burden is 2 hands' }, el('span', { class: 'muted' }, 'Hands'), el('span', { class: `hand${used >= 1 ? ' on' : ''}` }), el('span', { class: `hand${used >= 2 ? ' on' : ''}` }), el('span', { class: 'muted' }, `${used} / 2`));
  const weapons = el('div', { class: 'card' }, el('h3', {}, 'Active weapons', hands));
  const primary = activeWeapons(c).find((w) => w.slot === 'Primary');
  const secondary = activeWeapons(c).find((w) => w.slot === 'Secondary');
  const emptySlot = (name: string) => el('div', { class: 'slot empty' }, el('div', { class: 'top' }, el('span', { class: 'cat' }, name), el('span', { class: 'nm', style: 'font-weight:400' }, 'Empty')));
  weapons.append(primary ? weaponSlot(ctx, primary) : emptySlot('Primary'));
  if (secondary) weapons.append(weaponSlot(ctx, secondary));
  else if (used < 2) weapons.append(emptySlot('Secondary'));

  const armorBody: Array<Node | string> = [];
  if (c.activeArmor) {
    const a = c.activeArmor;
    const un = el('button', { class: 'small', type: 'button' }, 'Unequip');
    un.addEventListener('click', () => { c.carriedArmor.push(a); c.activeArmor = undefined; ctx.render(); });
    const actions = actionRow(ctx, `armor:${a.name}`, a.automation, a.feature?.name ?? a.name);
    armorBody.push(share(ctx, el('div', { class: 'slot' }, el('div', { class: 'top' }, el('span', { class: 'nm' }, a.name)), armorBadges(a), ...(a.feature ? [el('div', { class: 'feat', style: 'margin-top:6px' }, el('div', { class: 'ft' }, a.feature.name), rich(a.feature.text))] : []),
      ...(attachmentControls(ctx, a) ? [attachmentControls(ctx, a)!] : []),
      el('div', { class: 'inventory-controls' }, ...(actions ? [actions] : []), un)), { category: 'armor', item: a }));
  } else {
    armorBody.push(el('div', { class: 'slot empty' }, 'No armor equipped'));
  }

  const rows: HTMLElement[] = [];
  const equipBtn = (fn: () => void) => { const b = el('button', { class: 'small', type: 'button' }, 'Equip'); b.addEventListener('click', fn); return b; };
  for (const w of c.carriedWeapons) {
    rows.push(share(ctx, el('tr', {}, el('td', {}, el('b', {}, gradedItemName(w, tierGrade(w.tier))), weaponBadges(w), ...(attachmentControls(ctx, w) ? [attachmentControls(ctx, w)!] : [])), featureCell(w.feature), el('td', { class: 'controls-cell' }, el('div', { class: 'inventory-controls' }, equipBtn(() => equipWeapon(ctx, w))))), { category: 'weapon', item: w }, true));
  }
  for (const a of c.carriedArmor) {
    rows.push(share(ctx, el('tr', {}, el('td', {}, el('b', {}, gradedItemName(a, tierGrade(a.tier))), armorBadges(a), ...(attachmentControls(ctx, a) ? [attachmentControls(ctx, a)!] : [])), featureCell(a.feature), el('td', { class: 'controls-cell' }, el('div', { class: 'inventory-controls' }, equipBtn(() => equipArmor(ctx, a))))), { category: 'armor', item: a }, true));
  }
  const table = el('table', { class: 't inventory-table equipment-table' }, el('thead', {}, el('tr', {}, el('th', {}, 'Name'), el('th', {}, 'Feature'), el('th', { class: 'controls-cell' }, 'Actions'))), el('tbody', {}, ...rows));
  const entries = [...c.carriedWeapons, ...c.carriedArmor];
  const search = inventorySearch(ctx, 'equipment', rows.map((node, i) => ({ node, text: `${entries[i].name} ${entries[i].feature?.name ?? ''} ${entries[i].feature?.text ?? ''}` })));
  return el('div', {}, el('div', { class: 'eq-top' }, weapons, card('Active armor', null, ...armorBody)), el('div', { class: 'card', style: 'margin-top:14px' }, el('h3', {}, 'Carried, not equipped', search.input), rows.length ? table : el('span', { class: 'muted' }, 'Nothing carried'), search.none));
}

export function featureCell(f?: { name: string; text: string }): HTMLElement {
  return f ? el('td', {}, el('b', {}, f.name), ' ', el('span', { class: 'muted' }, ...inline(f.text))) : el('td', { class: 'muted' }, '-');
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

/** Attachment chips with Detach buttons, shown on weapon and armor cards. */
export function attachmentControls(ctx: SheetCtx, gear: Weapon | Armor): HTMLElement | null {
  const { c, opts } = ctx;
  if (!gear.attachments?.length) return null;
  return el('div', { class: 'badges gear-attachments' }, ...gear.attachments.map((attachment, index) => {
    const detach = el('button', { class: 'small', type: 'button', title: `Detach ${attachment.item.name} and return it to the inventory` }, 'Detach');
    detach.disabled = !!opts.readOnly?.();
    detach.addEventListener('click', () => {
      try {
        const lines = detachItem(c, gear, index);
        opts.onLog?.(formatActionReport({ title: `${attachment.item.name} - Detach`, character: c.name, lines }), rollSourceFor(c, `item:${attachment.item.name}`));
        ctx.render();
      } catch (e) { opts.onLog?.((e as Error).message); }
    });
    return el('span', { class: 'tag' }, `Attached: ${attachment.item.name}`, detach);
  }));
}
