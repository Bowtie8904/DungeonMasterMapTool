// Evasion, armor, damage thresholds, HP and Stress with their source tooltips; the Hope and Proficiency tracks; the
// trait sidebar; and the minimised window's strip.
import { signed } from '../../core/util/format';
import { sharedText } from '../text-catalog';
import { el, setDisabledReason } from '../../core/dom';
import { TRAIT_ACTIONS, TRAIT_ORDER } from '../data';
import { StatSource, derivedStats, statBreakdown, withDerivedValues, traitTotal } from '../engine';
import { setManualStat } from '../engine';
import { companionHopeTraining } from '../companion';
import { hpHealingFloor } from '../death';
import { icon, iconButton } from '../../icons';
import type { SheetCtx } from './context';
import { pips, vital } from './widgets';
import { numberEdit, slotEditor } from './edit-controls';
import { refreshActions } from './automation-rows';

export function hopePips(ctx: SheetCtx, compact = false): HTMLElement {
  const { c, opts } = ctx;
  const track = pips(c.hope, 'hope', 'var(--hope)', true, ctx.render, c.scars, 0, 0, undefined, !compact || opts.readOnly?.() !== true, compact);
  // The Hope slots trained companion options give.
  let index = c.hope.slots;
  for (const option of companionHopeTraining(c)) for (let n = 0; n < option.slots; n++) {
    const slot = track.children[--index] as HTMLElement | undefined;
    if (slot) {
      slot.classList.add('companion-hope');
      slot.textContent = '\u2726';
      slot.title = sharedText(slot.classList.contains('scarred') ? 'sheet.vitals.companionHopeScarred' : 'sheet.vitals.companionHope', { option: option.name, companion: c.companion!.name });
      slot.setAttribute('aria-label', slot.title);
    }
  }
  return track;
}

export function proficiencyPips(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const draft = { ...c.proficiency };
  return pips(draft, 'prof', 'var(--accent)', true, () => {
    if (!ctx.canEdit()) return;
    setManualStat(c, 'proficiency', draft.on);
    ctx.render();
  }, 0, 0, 0, undefined, ctx.canEdit());
}

export function traits(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const traits = el('div', { class: 'traits', title: sharedText('sheet.traits.title') });
  for (const name of TRAIT_ORDER) {
    const t = c.traits.find((x) => x.name === name)!;
    const mark = el('span', {
      class: `trait-mark${t.marked ? ' marked' : ''}`,
      role: 'img',
      title: sharedText('sheet.traits.markTitle'),
    });
    mark.setAttribute('aria-label', sharedText(t.marked ? 'sheet.traits.marked' : 'sheet.traits.unmarked', { trait: name }));
    mark.addEventListener('click', (e) => e.stopPropagation());
    const th2 = el('div', { class: 'th' }, el('span', { class: 'nm' }, name));
    if (t.spellcast) th2.append(el('span', { class: 'spell', title: sharedText('sheet.traits.spellcast') }, '\u2726'));
    const total = traitTotal(c, name);
    const md = ctx.canEdit() ? numberEdit(ctx, sharedText('sheet.traits.baseAria', { trait: name }), t.mod, value => { setManualStat(c, `trait.${name}`, value); }, 99)
      : el('span', { class: 'md', title: total !== t.mod ? sharedText('sheet.traits.modified', { base: signed(t.mod) }) : '' }, signed(total));
    md.classList.add('md');
    if (!ctx.canEdit() && total !== t.mod) md.style.color = total > t.mod ? 'var(--hope, #4a9)' : 'var(--hp, #c55)';
    const tile = el('div', { class: 'trait' }, mark, th2, md, el('span', { class: 'vb' }, TRAIT_ACTIONS[name]));
    tile.addEventListener('click', () => ctx.rolls.duality(name, name, [`trait:${name}`]));
    traits.append(tile);
  }
  return traits;
}

export function miniStrip(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  return withDerivedValues(c, () => buildMiniStrip(ctx));
}

export function buildMiniStrip(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const interactive = opts.readOnly?.() !== true;
  const resources = el('div', { class: 'mini-resources', role: 'group', ariaLabel: sharedText('sheet.mini.resourcesAria') },
    vital(sharedText('sheet.vital.hp'), pips(c.hp, 'hp', 'var(--hp)', false, ctx.render, 0, c.permanentHp, hpHealingFloor(c) - (c.permanentHp ?? 0), undefined, interactive, true)),
    vital(sharedText('sheet.vital.stress'), pips(c.stress, 'stress', 'var(--stress)', false, ctx.render, 0, 0, 0, undefined, interactive, true)),
    vital(sharedText('sheet.vital.armor'), pips(c.armorTrack, 'armor', 'var(--armor)', false, ctx.render, 0, 0, 0, undefined, interactive, true)),
    vital(sharedText('sheet.vital.hope'), hopePips(ctx, true)));
  const strip = el('div', { class: 'mini-strip' });
  const evasion = el('div', { class: 'mini-evasion', title: sharedText('sheet.vital.evasion') },
    el('span', { class: 'nm' }, sharedText('sheet.vital.evasion')), el('span', { class: 'md' }, String(derivedStats(c).evasion)));
  const group = el('div', { class: 'mini-traits', role: 'group', ariaLabel: sharedText('sheet.traitsAria') });
  for (const name of TRAIT_ORDER) {
    const base = c.traits.find((x) => x.name === name)!.mod;
    const total = traitTotal(c, name);
    const md = el('span', { class: 'md' }, signed(total));
    if (total !== base) md.style.color = total > base ? 'var(--hope, #4a9)' : 'var(--hp, #c55)';
    const tile = el('button', { type: 'button', class: 'mini-trait', title: sharedText('sheet.traits.roll', { trait: name }), disabled: opts.readOnly?.() === true }, el('span', { class: 'nm' }, name), md);
    tile.addEventListener('click', () => ctx.rolls.duality(name, name, [`trait:${name}`]));
    group.append(tile);
  }
  const damage = iconButton('shield', sharedText('sheet.vitals.takeDamage'), () => ctx.dialogs.damage(document.body));
  damage.classList.add('mini-damage');
  damage.disabled = opts.readOnly?.() === true;
  // Help an Ally: the sheet header's dialog, opened on the page body because the minimised window hides the sheet.
  const help = iconButton('handshake', sharedText('sheet.header.helpAlly'), () => {
    void ctx.dialogs.help(undefined, document.body).catch((e: Error) => opts.onLog?.(sharedText('sheet.error.helpAlly', { problem: e.message })));
  });
  help.classList.add('mini-damage', 'mini-help');
  setDisabledReason(help, opts.onHelpAlly ? undefined : sharedText('sheet.header.helpAllyUnavailable'), sharedText('sheet.header.helpAllyTitle'));
  if (opts.readOnly?.() === true) help.disabled = true;
  strip.append(evasion, damage, help, el('span', { class: 'mini-sep', ariaHidden: 'true' }), group);
  return el('div', { class: 'mini-summary dh' }, resources, strip);
}

export function vitals(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const th = derivedStats(c);
  const thr = (n: string, t: string) => el('div', { class: 'thr' }, el('div', { class: 'n' }, n), el('div', { class: 't' }, t));
  const sep = () => el('span', { class: 'thr-sep' }, '|');
  const srcs = statBreakdown(c);
  const withSources = (v: HTMLElement, rows: StatSource[], total: number | string, note = '') => {
    v.classList.add('has-src');
    v.tabIndex = 0;
    const row = (r: StatSource) => r.problem
      ? el('div', { class: 'sr problem', title: r.problem }, el('span', {}, `${r.label}: ${r.problem}`), el('b', {}, '⚠'))
      : el('div', { class: 'sr' }, el('span', {}, r.label), el('b', {}, signed(r.value)));
    const tooltip = el('div', { class: 'stat-tooltip', role: 'tooltip' }, ...rows.map(row), el('div', { class: 'sr tot' }, el('span', {}, note || sharedText('sheet.vitals.total')), el('b', {}, String(total))));
    if (rows.some(r => r.problem)) v.classList.add('src-problem');
    tooltip.id = `stat-source-${Math.random().toString(36).slice(2)}`;
    v.setAttribute('aria-describedby', tooltip.id);
    const show = () => ctx.layout.showTooltip(tooltip, v);
    const hide = () => ctx.layout.hideTooltip();
    v.addEventListener('mouseenter', show);
    v.addEventListener('focus', show);
    v.addEventListener('mouseleave', hide);
    v.addEventListener('blur', hide);
    return v;
  };
  const thresholds = vital(sharedText('sheet.vitals.thresholds'), el('div', { class: 'thresholds' }, thr(`< ${th.major}`, sharedText('sheet.vitals.minor')), sep(), thr(String(th.major), sharedText('sheet.vitals.major')), sep(), thr(String(th.severe), sharedText('sheet.vitals.severe'))), 'v-th');
  const damageButton = el('button', { type: 'button', class: 'dh-dmg-btn', title: sharedText('sheet.vitals.takeDamage') },
    icon('shield'), sharedText('sheet.vitals.takeDamageLink'));
  damageButton.addEventListener('click', (e) => { e.stopPropagation(); ctx.dialogs.damage(); });
  thresholds.querySelector('.lbl')?.append(damageButton);
  return el(
    'section', { class: 'vitals' },
    el(
      'div', { class: 'v-left' },
      withSources(vital(sharedText('sheet.vital.evasion'), ctx.canEdit() ? numberEdit(ctx, sharedText('sheet.vitals.evasionBaseAria'), c.evasion, value => { setManualStat(c, 'evasion', value); })
        : el('div', { class: 'big' }, String(th.evasion)), 'v-e'), srcs.evasion, th.evasion),
      withSources(vital(sharedText('sheet.vital.armor'), pips(c.armorTrack, 'armor', 'var(--armor)', false, () => refreshActions(ctx), 0, 0, 0, slotEditor(ctx, 'armor')), 'v-a'), srcs.armor, th.armorSlots, sharedText('sheet.vitals.armorSlots')),
      withSources(thresholds,
        [...srcs.major.map((r) => ({ ...r, label: sharedText('sheet.vitals.majorSource', { label: r.label }) })), ...srcs.severe.map((r) => ({ ...r, label: sharedText('sheet.vitals.severeSource', { label: r.label }) }))], `${th.major} / ${th.severe}`, sharedText('sheet.vitals.totalThresholds')),
      vital(sharedText('sheet.vital.hp'), pips(c.hp, 'hp', 'var(--hp)', false, ctx.render, 0, c.permanentHp, hpHealingFloor(c) - (c.permanentHp ?? 0), slotEditor(ctx, 'hp')), 'v-hp'),
      vital(sharedText('sheet.vital.stress'), pips(c.stress, 'stress', 'var(--stress)', false, ctx.render, 0, 0, 0, slotEditor(ctx, 'stress')), 'v-st'),
    ),
  );
}
