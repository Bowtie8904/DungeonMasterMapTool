// Subtle left-side overlay listing the player's active effects, grouped by character.

import { el } from './login';
import { rich } from './daggerheart/rich';
import type { CharacterSheet } from './daggerheart/data';
import type { ActiveEffect } from './daggerheart/engine';
import { isManualOverride } from './daggerheart/engine';
import { isVitalityEffect } from './daggerheart/vitality';
import { dicePoolEffectKeys, isPoolDie } from './daggerheart/dice-pool-v2';

export interface EffectGroup {
  actorId: string;
  name: string;
  character: CharacterSheet;
}

export interface EffectSource {
  title: string;
  text: string;
}

/** Resolve brewed effects from current rules, including effects saved before descriptions were added. */
export function mutagenEffectSource(c: CharacterSheet, e: ActiveEffect): EffectSource | null {
  const features = [...c.features, ...c.heritage];
  for (const feature of features) {
    for (const action of feature.automation?.actions ?? []) {
      if (!action.mutagens) continue;
      const benefit = action.mutagens.benefits.find(b => b.effect.name === e.name);
      if (benefit && e.source === feature.name)
        return { title: benefit.effect.name, text: benefit.effect.text ?? e.text ?? '' };
      if (e.lockedHp && (e.source === feature.name || e.source === e.name)) {
        const source = features.find(f => f.name === e.name);
        return { title: `From ${e.name}`, text: source?.text ?? e.text ?? '' };
      }
      if (e.name === feature.name && e.source === feature.name)
        return { title: feature.name, text: e.text ?? '' };
    }
  }
  return null;
}

/** The action that started the effect, with its description when available. */
export function effectSource(c: CharacterSheet, e: ActiveEffect): EffectSource | null {
  const mutagen = mutagenEffectSource(c, e);
  if (mutagen) return mutagen;
  const name = e.source?.trim().toLowerCase();
  let sourceText: string | undefined;
  if (name) {
    const same = (n: string) => n.trim().toLowerCase() === name;
    const feature = [...c.features, ...c.heritage].find((f) => same(f.name));
    if (feature?.text) sourceText = feature.text;
    const card = c.loadout.find((d) => same(d.name));
    if (card?.text) sourceText = card.text;
    for (const gear of [...c.activeWeapons, ...(c.activeArmor ? [c.activeArmor] : [])]) {
      if (gear.feature?.text && (same(gear.feature.name) || same(gear.name))) sourceText = gear.feature.text;
    }
    const item = c.inventory.find((i) => same(i.name));
    if (item?.note) sourceText = item.note;
  }
  const text = [e.text, sourceText].filter((value): value is string => !!value?.trim());
  if (!e.source?.trim() && !text.length) return null;
  return {
    title: e.source?.trim() ? `From ${e.source.trim()}` : e.name,
    text: [...new Set(text)].join('\n\n'),
  };
}

export function renderEffects(
  host: HTMLElement,
  groups: EffectGroup[],
  expanded: Set<string>,
  onRemove: (group: EffectGroup, effect: ActiveEffect) => void,
  onToggle: () => void,
): void {
  const blocks: HTMLElement[] = [];
  for (const g of groups) {
    // Task Z3: the dice of a pool the sheet shows are hidden, as on the sheet's effects page (isPoolDie, v1 and v2 dice alike).
    const pools = dicePoolEffectKeys(g.character);
    const effects = (g.character.effects ?? []).filter(e => !isPoolDie(e, pools) && !isManualOverride(e) && !isVitalityEffect(e));
    if (!effects.length) continue;
    const rows = effects.map((e) => {
      const key = `${g.actorId}:${e.id}`;
      const open = expanded.has(key);
      const label = el('button', { class: 'effect-name', type: 'button', title: open ? 'Hide source' : 'Show source' }, e.name);
      label.setAttribute('aria-expanded', String(open));
      label.addEventListener('click', () => {
        if (expanded.has(key)) expanded.delete(key); else expanded.add(key);
        onToggle();
      });
      const remove = el('button', { class: 'effect-remove', type: 'button', title: `Remove ${e.name}` }, '\u00D7');
      remove.disabled = !!e.lockedHp || !!e.dmManaged;
      if (e.dmManaged) remove.title = 'Only the DM can remove this effect.';
      else if (e.lockedHp) remove.title = 'This HP lock ends only when you rest.';
      remove.setAttribute('aria-label', `Remove ${e.name}`);
      remove.addEventListener('click', () => {
        if (e.dmManaged || e.lockedHp) return;
        expanded.delete(key); onRemove(g, e);
      });
      const row = el('div', { class: `effect-row ${e.kind}${open ? ' open' : ''}` }, el('div', { class: 'effect-head' }, label, remove));
      if (open) {
        const src = effectSource(g.character, e);
        row.append(el('div', { class: 'effect-source' },
          ...(src ? [el('div', { class: 'effect-source-title' }, src.title),
            ...(src.text ? [rich(src.text)] : [el('span', { class: 'muted' }, 'No description.')])]
            : [el('span', { class: 'muted' }, 'No description.')])));
      }
      return row;
    });
    blocks.push(el('div', { class: 'effect-group' }, el('div', { class: 'effect-group-name' }, g.name), ...rows));
  }
  host.replaceChildren(...blocks);
}
