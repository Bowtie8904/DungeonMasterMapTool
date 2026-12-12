// Small building blocks of the character sheet that need nothing but their arguments: track pips, tags, weapon and armor
// badges, cards, vital boxes and feature cards.
import { el } from '../../core/dom';
import { sharedText } from '../text-catalog';
import type { Armor, Feature, Track, Weapon } from '../data';
import { actionButtonText } from '../engine';
import { rich } from '../rich';
import { isAutomation, type Automation } from '../../automation/schema';

export function pips(track: Track, kind: string, color: string, round = false, onChange?: () => void, scars = 0, permanent = 0, temporary = 0, onSlotEdit?: (slots: number) => void, interactive = true, availableOnly = false): HTMLElement {
  const box = el('div', { class: 'pips' });
  box.dataset.kind = kind;
  box.style.setProperty('--c', color);
  const btns: HTMLButtonElement[] = [];
  const paint = () => btns.forEach((b, i) => b.classList.toggle('on', i < track.on));
  for (let i = 0; i < (availableOnly ? Math.min(track.slots, track.total - scars) : track.total); i++) {
    const locked = i >= track.slots || i < permanent + temporary;
    const scarred = i >= track.total - scars;
    const b = el('button', { type: 'button', disabled: !interactive || locked && (!onSlotEdit || i < permanent + temporary), class: `pip${round ? ' round' : ''}${locked ? ' locked' : ''}${scarred ? ' scarred' : ''}${i < permanent ? ' permanent-hp' : ''}`, title: i < permanent ? sharedText('sheet.pips.permanentHp') : scarred ? sharedText('sheet.pips.scarred') : onSlotEdit ? (i >= track.slots ? sharedText('sheet.pips.enableSlots', { kind, slot: i + 1 }) : sharedText('sheet.pips.disableSlots', { kind, slot: i + 1 })) : locked ? sharedText('sheet.pips.locked') : '' }, i < permanent ? '×' : scarred ? 'X' : '');
    b.setAttribute('aria-label', `${kind} ${i + 1}`);
    if (i >= permanent && i < permanent + temporary) {
      b.title = sharedText('sheet.pips.lockedUntilRest');
      b.textContent = 'X';
    }
    b.addEventListener('click', () => {
      if (!interactive) return;
      if (onSlotEdit) {
        if (i < permanent + temporary) return;
        onSlotEdit(i >= track.slots ? i + 1 : i);
        return;
      }
      if (locked) return;
      track.on = Math.max(permanent + temporary, track.on === i + 1 ? i : i + 1);
      paint();
      onChange?.();
    });
    btns.push(b);
    box.append(b);
  }
  paint();
  return box;
}

export const tag = (text: string, cls = '') => el('span', { class: `tag ${cls}`.trim() }, text);

export function weaponBadges(w: Weapon): HTMLElement {
  return el('div', { class: 'badges' }, tag(w.damageType, w.damageType), tag(w.slot), tag(w.trait), tag(w.range), tag(w.damage), tag(sharedText('sheet.badge.hands', { hands: w.hands })), tag(sharedText('sheet.badge.tier', { tier: w.tier })));
}

export function armorBadges(a: Armor): HTMLElement {
  const base = a.major !== undefined && a.severe !== undefined ? [tag(`${a.major} / ${a.severe}`)] : [];
  return el('div', { class: 'badges' }, tag(sharedText('sheet.badge.armorScore', { score: a.score })), ...base, tag(sharedText('sheet.badge.tier', { tier: a.tier })));
}

/**
 * Whether a feature's automation offers its own actions, which replace the plain Hope "Use" button: an action rule, which the
 * feature's row renders, or an after-roll rule, which the roll cards offer (it pays its own cost there).
 */
export function offersActions(automation: Automation | undefined): boolean {
  if (!isAutomation(automation)) return false;
  const rules = (automation as { rules?: unknown }).rules;
  return Array.isArray(rules) && rules.some(rule => {
    const trigger = (rule as { trigger?: { type?: unknown; phase?: unknown } } | null)?.trigger;
    return trigger?.type === 'action' || trigger?.type === 'roll' && trigger.phase === 'after';
  });
}

/**
 * The Use button of a Hope feature without an automation action (it only spends its Hope): the feature's own `texts.button`, else the
 * generic word.
 */
export function hopeUseText(f: Feature): string {
  return f.automation?.texts?.button ?? sharedText('sheet.feature.use');
}

export function featureCard(f: Feature, onUse?: () => void): HTMLElement {
  const name = el('div', { class: 'ft' }, el('span', { class: 'feature-name' }, f.name));
  if (onUse) {
    const b = el('button', { class: 'small', type: 'button', textContent: actionButtonText(hopeUseText(f), { source: f.name }, sharedText('sheet.feature.hopeCost', { cost: f.cost ?? 0 })) });
    b.addEventListener('click', onUse);
    name.append(b);
  }
  return el('div', { class: `feat${f.hope ? ' hope' : ''}` }, el('div', { class: 'src' }, f.source), name, rich(f.text));
}

/** A sheet card with its title, an optional control right of the title, and its body. */
export function card(title: string, right: Node | null, ...body: Array<Node | string>): HTMLElement {
  const h = el('h3', {}, title);
  if (right) h.append(el('span', { class: 'right' }, right));
  return el('div', { class: 'card' }, h, ...body);
}

export const levelBox = (v: number, l: string) => el('div', { class: 'level-box' }, el('div', { class: 'v' }, String(v)), el('div', { class: 'l' }, l));
export const vital = (label: string, body: HTMLElement, cls = '') => el('div', { class: `vital ${cls}`.trim() }, el('div', { class: 'lbl' }, label), body);
