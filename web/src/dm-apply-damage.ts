// Apply damage on the DM chat page (docs/DM_CHAT.md): a player's damage roll card gets a button that opens a picker of the
// adversaries on the DM's open map, named by their DM-only marker color. The DM picks one or more, sets Normal, Resistant,
// Immune or Double per target, and the host marks the HP the thresholds give; the last HP defeats the adversary.
import { el, CANCEL_LABEL } from './core/dom';
import { stepper } from './core/stepper';
import { damageTypeChoice, type DamageTypeId } from './daggerheart/game-choice';
import { severityLabel, severityOf } from './daggerheart/damage';
import { icon } from './icons';
import { isAnyKey, isKey } from './keys';
import type { DmAppliedDamage, MarkerColor, RollMessage } from './protocol';
import { isAdversaryDamage } from './chat';

/** An adversary the dialog offers (host `AdversaryDamage.targets`). */
export interface DamageTarget {
  tokenId: string;
  name: string;
  color?: MarkerColor;
  markedHp: number;
  maxHp: number;
  markedStress?: number;
  maxStress?: number;
  dead: boolean;
  hidden: boolean;
  /** The statblock's "Major/Severe" text; "None" (or blank) for a Minion. */
  thresholds: string;
  features: Array<{ name: string; classification: string; description: string }>;
  /** Tiles from the rolling character's token, and its Daggerheart range; absent when that token is not on the map. */
  distance?: number;
  range?: string;
}

export interface DamageTargets { targets: DamageTarget[]; fromToken?: boolean }

/** How a target takes the damage: as it is, halved (resistance), not at all (immunity) or doubled. */
export type DamageModifier = 'normal' | 'resistant' | 'immune' | 'double';

const MODIFIERS: ReadonlyArray<[DamageModifier, string]> = [['normal', 'Normal'], ['resistant', 'Resistant'], ['immune', 'Immune'], ['double', 'Double']];

const rollTags = (m: Pick<RollMessage, 'source'>): string[] => m.source?.split(',') ?? [];

/**
 * Whether the DM gets Apply damage on this roll: an open damage roll of a player (weapon, spell or feature damage, a Tag
 * Team's combined damage, a thrown potion) that is no damage players take themselves.
 */
export function isPlayerDamageRoll(m: RollMessage): boolean {
  return m.fromId !== 'dm' && m.secret !== true && m.kind !== 'duality' && rollTags(m).includes('damage') && !isAdversaryDamage(m)
    && Number.isFinite(m.total);
}

/** A player damage roll's type: magic for magic or spell damage (a magic weapon's roll carries `magicdamage`), else physical. */
export function rollDamageType(m: RollMessage): DamageTypeId {
  const tags = rollTags(m);
  return tags.includes('magicdamage') || tags.includes('spelldamage') ? 'magic' : 'physical';
}

/** Major and Severe from a statblock's "8/15"; null for "None" (Minions), blank or malformed text. */
export function parseThresholds(text: string | undefined): [number, number] | null {
  const match = /^\s*(\d+)\s*\/\s*(\d+)\s*$/.exec(text ?? '');
  return match ? [Number(match[1]), Number(match[2])] : null;
}

/** The X of a "Minion (X)" feature, or null for an adversary that is no Minion. */
export function minionSize(target: Pick<DamageTarget, 'features'>): number | null {
  for (const feature of target.features) {
    const match = /^\s*minion\s*\(\s*(\d+)\s*\)/i.exec(feature.name);
    if (match) return Number(match[1]);
  }
  return null;
}

/** A sentence that only applies sometimes ("While Protected, ..."); only the DM knows whether it does now. */
const CONDITIONAL = /^\s*(?:while|when|whenever|until|if|after|once)\b/i;
const DEFENSE = /\b(resistant to|resistance to|immune to|immunity to|takes? double)\s+(physical|magic|all)\s+damage\b/gi;

/**
 * What the statblock says about damage of `type`: the first Passive feature with an unconditional sentence such as "is
 * resistant to physical damage", "has immunity to all damage" or "takes double magic damage" (immunity beats resistance and
 * double), and the feature's name and text; null when none says so.
 */
export function statblockDefense(target: Pick<DamageTarget, 'features'>, type: DamageTypeId):
  { modifier: DamageModifier; feature: string; text: string } | null {
  let found: { modifier: DamageModifier; feature: string; text: string } | null = null;
  for (const feature of target.features) {
    if (!/^\s*passive\b/i.test(feature.classification)) continue;
    for (const sentence of feature.description.split(/\.\s+/)) {
      if (CONDITIONAL.test(sentence)) continue;
      for (const match of sentence.matchAll(DEFENSE)) {
        if (match[2].toLowerCase() !== 'all' && match[2].toLowerCase() !== type) continue;
        const kind = match[1].toLowerCase();
        const modifier: DamageModifier = kind.startsWith('immun') ? 'immune' : kind.startsWith('take') ? 'double' : 'resistant';
        if (!found || modifier === 'immune' && found.modifier !== 'immune')
          found = { modifier, feature: feature.name, text: `${feature.name}: ${feature.description}` };
      }
    }
  }
  return found;
}

/** The damage after the modifier: halved rounded up (as the players' Take damage dialog), none, or doubled. */
export function modifiedDamage(damage: number, modifier: DamageModifier): number {
  const base = Math.max(0, Math.floor(damage));
  return modifier === 'immune' ? 0 : modifier === 'resistant' ? Math.ceil(base / 2) : modifier === 'double' ? base * 2 : base;
}

/** What `damage` does to a target: the HP it marks (capped at the HP left), whether that defeats it, and a short label. */
export function damageResult(damage: number, modifier: DamageModifier, target: Pick<DamageTarget, 'thresholds' | 'markedHp' | 'maxHp' | 'features'>):
  { effective: number; hp: number; defeated: boolean; label: string; severity: string } {
  const effective = modifiedDamage(damage, modifier);
  const left = Math.max(0, target.maxHp - target.markedHp);
  if (effective <= 0) return { effective, hp: 0, defeated: false, label: 'No damage', severity: 'No damage' };
  const thresholds = parseThresholds(target.thresholds);
  if (!thresholds) return { effective, hp: left, defeated: left > 0, label: 'Defeated', severity: 'Minion' };
  // Massive Damage (twice the Severe threshold marks 4 HP) always applies.
  const severity = severityOf(effective, thresholds[0], thresholds[1], true);
  const hp = Math.min(severity, left);
  const defeated = hp > 0 && target.markedHp + hp >= target.maxHp;
  const text = `${severityLabel(severity)} · ${severity} HP`;
  return { effective, hp, defeated, label: `${text}${defeated ? ', defeated' : ''}`, severity: text };
}

/**
 * What the DM's numbers mark on a target: `hp` HP (kept between 0 and the HP left) and `stress` Stress. Stress past the
 * free Stress marks exactly 1 HP instead (SRD: "When a character must mark 1 or more Stress but can't, they mark 1 HP
 * instead"); the last HP defeats it. `hpTotal` counts that HP too.
 */
export function targetMarks(target: Pick<DamageTarget, 'markedHp' | 'maxHp' | 'markedStress' | 'maxStress'>, hp: number, stress: number):
  { hp: number; stress: number; stressHp: boolean; hpTotal: number; defeated: boolean; freeStress: number } {
  const left = Math.max(0, target.maxHp - target.markedHp);
  const freeStress = Math.max(0, (target.maxStress ?? 0) - (target.markedStress ?? 0));
  const chosen = Math.max(0, Math.min(left, hp));
  const asked = Math.max(0, stress);
  const stressHp = asked > freeStress;
  const hpTotal = Math.min(left, chosen + (stressHp ? 1 : 0));
  return { hp: chosen, stress: Math.min(asked, freeStress), stressHp, hpTotal, freeStress,
    defeated: hpTotal > 0 && target.markedHp + hpTotal >= target.maxHp };
}

/** A round swatch of a marker color (dark outline so light colors read on the panel). */
export function markerDot(color: MarkerColor | undefined, cls = 'marker-dot'): HTMLElement {
  const dot = el('span', { class: cls });
  dot.setAttribute('aria-hidden', 'true');
  if (color) dot.style.background = color.hex;
  else dot.classList.add('none');
  return dot;
}

/** The DM-only lines on a roll card: one chip per adversary the damage was applied to, each with Undo. */
export function appliedDamageChips(applied: DmAppliedDamage[] | undefined, undo: (entry: string) => void): HTMLElement | null {
  if (!applied?.length) return null;
  return el('div', { class: 'dm-damage-applied' }, ...applied.map(item => {
    const undoButton = el('button', { type: 'button', class: 'dm-damage-undo',
      title: `Undo: give ${item.name} back ${item.hp} HP${item.stress ? ` and ${item.stress} Stress` : ''}` }, 'Undo');
    undoButton.addEventListener('click', () => undo(item.entry));
    return el('span', { class: 'dm-damage-chip' }, markerDot(item.color),
      el('span', { class: 'dm-damage-text' }, `${item.color ? `${item.color.name} ` : ''}${item.name}: ${appliedText(item)}`),
      undoButton);
  }));
}

/** "4 HP (3 +1), 1 Stress, 1 HP from Stress, defeated": what one applied target marked. */
export function appliedText(item: Pick<DmAppliedDamage, 'hp' | 'adjust' | 'stress' | 'stressHp' | 'defeated'>): string {
  const adjust = item.adjust ?? 0;
  const base = item.hp - adjust - (item.stressHp ? 1 : 0);
  const parts = [item.hp || item.stress || item.stressHp
    ? `${item.hp} HP${adjust ? ` (${base} ${adjust > 0 ? '+' : '−'}${Math.abs(adjust)})` : ''}` : 'no damage'];
  if (item.stress) parts.push(`${item.stress} Stress`);
  if (item.stressHp) parts.push('1 HP from Stress');
  return parts.join(', ') + (item.defeated ? ', defeated' : '');
}

/** The Apply damage button of a roll card; plain "Apply again" once the roll was applied to someone. */
export function applyDamageButton(applied: boolean, open: () => void): HTMLElement {
  const button = el('button', { type: 'button', class: `small take-damage apply-damage${applied ? '' : ' primary'}`,
    title: 'Apply this damage to adversaries on your map' }, icon('sword'), applied ? 'Apply again' : 'Apply damage');
  button.addEventListener('click', open);
  return el('div', { class: 'roll-actions' }, button);
}

/** One target to mark: `hp` the DM's HP (`baseHp` what the thresholds gave), `stress` the Stress to mark. */
export interface ApplyDamageHit { tokenId: string; hp: number; baseHp: number; stress: number; label: string }

export interface ApplyDamageOptions {
  roller: string;
  title: string;
  damage: number;
  type: DamageTypeId;
  targets: DamageTargets;
  /** Sends the hits; resolves with an error text, or undefined once the host applied them. */
  apply(hits: ApplyDamageHit[]): Promise<string | undefined>;
  /** Cancel, or the hits were applied: the window closes. */
  close(): void;
  /** Token IDs selected at the start (the DM map's selection); others and defeated adversaries are ignored. */
  selected?: readonly string[];
}

/** What the DM chat page asks the DM app to open (`dmChatHost.openApplyDamage`, the Apply damage window's `roll` query). */
export interface ApplyDamageRequest {
  /** The roll card's message; absent for the party strip's Apply damage (no roll, nothing recorded on a card). */
  id?: number; ts?: number; actorId?: string; roller: string; title: string; damage: number; type: DamageTypeId;
  /** The tokens selected on the DM map when the button was clicked (added by the DM app); preselected when they can take damage. */
  selected?: string[];
}

/** The request for a player damage roll card. */
export function applyDamageRequest(m: RollMessage): ApplyDamageRequest {
  return { id: Number(m.id), ts: m.ts, ...m.actorId && { actorId: m.actorId }, roller: m.from, title: m.label ?? 'Damage',
    damage: m.total, type: rollDamageType(m) };
}

/** Reads a request back (the window's `roll` query); null when it is not one. */
export function parseApplyDamageRequest(text: string | null): ApplyDamageRequest | null {
  try {
    const value = JSON.parse(text ?? '') as Partial<ApplyDamageRequest>;
    const card = value.id !== undefined || value.ts !== undefined;
    if (card && (!Number.isFinite(value.id) || !Number.isFinite(value.ts)) || !Number.isFinite(value.damage)) return null;
    return { ...card && { id: value.id!, ts: value.ts! }, ...typeof value.actorId === 'string' && { actorId: value.actorId },
      roller: String(value.roller ?? ''), title: String(value.title ?? 'Damage'), damage: value.damage!,
      type: value.type === 'magic' ? 'magic' : 'physical',
      ...Array.isArray(value.selected) && { selected: value.selected.filter((id): id is string => typeof id === 'string') } };
  } catch {
    return null;
  }
}

/**
 * The Apply damage form, which fills its own window (never the chat's narrow WebView): the incoming damage, the adversaries
 * of the DM's map and the actions row. Escape cancels and Enter applies, as in a dialog.
 */
export function applyDamageForm(options: ApplyDamageOptions): HTMLElement {
  let damage = Math.max(0, Math.floor(options.damage));
  let type: DamageTypeId = options.type;
  const chosen = new Map<string, DamageModifier | null>();
  const live = options.targets.targets.filter(target => !target.dead && target.markedHp < target.maxHp);
  const defeated = options.targets.targets.filter(target => !live.includes(target));
  const modifierOf = (target: DamageTarget): DamageModifier => chosen.get(target.tokenId) ?? statblockDefense(target, type)?.modifier ?? 'normal';
  for (const target of live) if (options.selected?.includes(target.tokenId)) chosen.set(target.tokenId, null);
  /** The DM's own HP per target; gone when the damage, its type or the target's resistance changes. */
  const hpOverride = new Map<string, number>();
  /** The Stress per target; kept when the damage changes. */
  const stressOf = new Map<string, number>();
  const marksOf = (target: DamageTarget) => {
    const result = damageResult(damage, modifierOf(target), target);
    return { result, ...targetMarks(target, hpOverride.get(target.tokenId) ?? result.hp, stressOf.get(target.tokenId) ?? 0) };
  };

  const amount = stepper({ value: damage, min: 0, max: 999, label: 'Damage', live: true, class: 'apply-damage-amount',
    onChange: value => { damage = value; hpOverride.clear(); render(); } });
  const typeChoice = damageTypeChoice('Damage type', type, value => { type = value; hpOverride.clear(); render(); });
  const list = el('div', { class: 'apply-damage-targets' });
  list.setAttribute('role', 'group');
  list.setAttribute('aria-label', 'Adversaries on this map');
  const minionHint = el('p', { class: 'hint apply-damage-minions' });
  const summary = el('span', { class: 'apply-damage-summary' });
  const status = el('p', { class: 'hint error apply-damage-status' });
  status.setAttribute('role', 'alert');
  const cancel = el('button', { type: 'button' }, CANCEL_LABEL);
  const confirm = el('button', { type: 'button', class: 'primary' }, 'Apply damage');

  const row = (target: DamageTarget): HTMLElement => {
    const on = chosen.has(target.tokenId);
    const modifier = modifierOf(target);
    const defense = statblockDefense(target, type);
    const marks = marksOf(target);
    const result = marks.result;
    const thresholds = parseThresholds(target.thresholds);
    const minion = minionSize(target);
    const after = target.markedHp + (on ? marks.hpTotal : 0);
    const maxStress = target.maxStress ?? 0;
    const meta = el('span', { class: 'apply-damage-meta' },
      ...target.color ? [el('span', { class: 'apply-damage-color' }, target.color.name)] : [],
      ...target.range ? [el('span', {}, target.range)] : [],
      el('span', {}, `HP ${after}/${target.maxHp}`),
      ...maxStress ? [el('span', {}, `Stress ${(target.markedStress ?? 0) + (on ? marks.stress : 0)}/${maxStress}`)] : [],
      el('span', { class: 'apply-damage-thresholds' }, thresholds ? `${thresholds[0]} / ${thresholds[1]}` : minion ? `Minion (${minion})` : 'No thresholds'));
    const modifiers = el('div', { class: 'apply-damage-modifiers' },
      ...MODIFIERS.map(([id, label]) => {
        const button = el('button', { type: 'button', class: modifier === id ? 'active' : '' }, label);
        button.setAttribute('aria-pressed', String(modifier === id));
        button.addEventListener('click', event => { event.stopPropagation(); chosen.set(target.tokenId, id); hpOverride.delete(target.tokenId); render(); });
        return button;
      }),
      ...defense && !chosen.get(target.tokenId) ? [el('span', { class: 'apply-damage-source', title: defense.text }, `from ${defense.feature}`)] : []);
    const amountLine = (key: 'hp' | 'stress', value: number, max: number, unit: string, changed: boolean, set: (value: number) => void) => {
      const control = stepper({ value, min: 0, max, label: `${unit} ${target.name} marks`, class: `apply-damage-mark ${key}${changed ? ' changed' : ''}`,
        onChange: next => { set(next); render(); } });
      control.element.dataset.focus = `${target.tokenId}:${key}`;
      return el('span', { class: 'apply-damage-amount-line' }, control.element, el('span', { class: `apply-damage-unit ${key}` }, unit));
    };
    const steppers = on ? el('div', { class: 'apply-damage-steppers' },
      amountLine('hp', marks.hp, Math.max(0, target.maxHp - target.markedHp), 'HP', hpOverride.has(target.tokenId) && marks.hp !== result.hp,
        value => hpOverride.set(target.tokenId, value)),
      // One past the free Stress: that step marks the 1 HP instead; more Stress than that changes nothing.
      ...maxStress ? [amountLine('stress', stressOf.get(target.tokenId) ?? 0, marks.freeStress + 1, 'Stress', (stressOf.get(target.tokenId) ?? 0) > 0,
        value => stressOf.set(target.tokenId, value))] : []) : null;
    // A click or key in a stepper changes its number, never the row's selection.
    steppers?.addEventListener('click', event => event.stopPropagation());
    steppers?.addEventListener('keydown', event => event.stopPropagation());
    const outcome = el('div', { class: 'apply-damage-result' },
      ...on ? [steppers!,
        el('small', { class: 'apply-damage-severity' }, result.severity, ...marks.defeated ? [el('b', { class: 'defeated' }, ', defeated')] : []),
        ...marks.stressHp ? [el('small', { class: 'apply-damage-overflow' }, `${marks.freeStress ? `${marks.freeStress} Stress free` : 'No Stress free'}, +1 HP instead`)] : [],
        ...result.effective !== damage ? [el('small', {}, `${damage} → ${result.effective}`)] : []]
        : [el('small', {}, 'Click to select')]);
    modifiers.dataset.focus = `${target.tokenId}:modifier`;
    modifiers.setAttribute('role', 'group');
    modifiers.setAttribute('aria-label', `How ${target.name} takes the damage`);
    const item = el('div', { class: `apply-damage-target${on ? ' on' : ''}`, tabIndex: 0 },
      markerDot(target.color, 'marker-dot large'),
      el('div', { class: 'apply-damage-main' },
        el('span', { class: 'apply-damage-name' }, el('b', {}, target.name), ...target.hidden ? [el('span', { class: 'apply-damage-hidden' }, 'hidden')] : []),
        meta, ...on ? [modifiers] : []),
      outcome);
    item.setAttribute('role', 'checkbox');
    item.setAttribute('aria-checked', String(on));
    const toggle = () => {
      if (chosen.has(target.tokenId)) chosen.delete(target.tokenId);
      else chosen.set(target.tokenId, null);
      render();
      (Array.from(list.children) as HTMLElement[]).find(child => child.dataset?.token === target.tokenId)?.focus();
    };
    item.dataset.token = target.tokenId;
    item.addEventListener('click', toggle);
    item.addEventListener('keydown', event => {
      if (event.target !== item || !isAnyKey(event, ' ', 'Enter')) return;
      event.preventDefault();
      event.stopPropagation();
      toggle();
    });
    return item;
  };

  const render = () => {
    // Rows are rebuilt: keep the focus on the same control (a stepper button, a resistance button).
    const active = document.activeElement as HTMLElement | null;
    const holder = active && list.contains(active) ? active.closest('[data-focus]') as HTMLElement | null : null;
    const focusKey = holder?.dataset.focus;
    const focusIndex = holder ? Array.from(holder.querySelectorAll('button, input')).indexOf(active!) : -1;
    list.replaceChildren(...live.map(row),
      ...live.length ? [] : [el('p', { class: 'hint' }, 'No adversary on your map can take damage.')],
      ...defeated.length ? [el('p', { class: 'hint apply-damage-defeated' }, `Defeated: ${defeated.map(t => `${t.color ? `${t.color.name} ` : ''}${t.name}`).join(', ')}`)] : []);
    if (focusKey) {
      const again = Array.from(list.querySelectorAll('[data-focus]')).find(node => (node as HTMLElement).dataset.focus === focusKey);
      (again?.querySelectorAll('button, input')[focusIndex] as HTMLElement | undefined)?.focus();
    }
    const picked = live.filter(target => chosen.has(target.tokenId));
    const minions = picked.filter(target => !parseThresholds(target.thresholds) && minionSize(target));
    if (minions.length) {
      const size = minionSize(minions[0])!;
      const extra = Math.floor(modifiedDamage(damage, modifierOf(minions[0])) / size);
      minionHint.textContent = `Minion (${size}): this damage defeats the target and ${extra} more minion${extra === 1 ? '' : 's'} within range. ${Math.max(0, minions.length - 1)} of ${extra} extra picked.`;
      minionHint.classList.toggle('warn', minions.length - 1 > extra);
      minionHint.hidden = false;
    } else minionHint.hidden = true;
    summary.replaceChildren(...picked.length ? picked.flatMap(target => {
      const marks = marksOf(target);
      return [markerDot(target.color), ` ${marks.hpTotal} HP${marks.stress ? `, ${marks.stress} Stress` : ''} `];
    })
      : ['Pick the adversary by its color.']);
    confirm.disabled = !picked.length;
    confirm.textContent = picked.length > 1 ? `Apply to ${picked.length} adversaries` : 'Apply damage';
  };

  const form = el('div', { class: 'apply-damage-form', tabIndex: -1 },
    el('h3', {}, 'Apply damage'),
    el('div', { class: 'apply-damage-incoming' },
      el('div', { class: 'apply-damage-who' }, el('b', {}, options.roller), el('span', {}, options.title)),
      amount.element, typeChoice.element),
    el('div', { class: 'apply-damage-caption' }, el('span', {}, 'Adversaries on your map'),
      el('span', {}, options.targets.fromToken ? `nearest to ${options.roller} first` : 'in map order')),
    list, minionHint, status,
    el('div', { class: 'acts apply-damage-actions' }, summary, cancel, confirm));
  form.addEventListener('keydown', event => {
    if (event.defaultPrevented) return;
    if (isKey(event, 'Escape') && !cancel.disabled) { event.preventDefault(); cancel.click(); }
    else if (isKey(event, 'Enter') && !confirm.disabled && !(event.target as HTMLElement | null)?.closest?.('button, input, .apply-damage-target')) {
      event.preventDefault();
      confirm.click();
    }
  });
  cancel.addEventListener('click', () => options.close());
  confirm.addEventListener('click', () => {
    const hits = live.filter(target => chosen.has(target.tokenId)).map(target => {
      const marks = marksOf(target);
      return { tokenId: target.tokenId, hp: marks.hp, baseHp: marks.result.hp, stress: stressOf.get(target.tokenId) ?? 0, label: marks.result.severity };
    });
    if (!hits.length) return;
    confirm.disabled = true;
    cancel.disabled = true;
    status.textContent = '';
    void options.apply(hits).then(error => {
      if (!error) { options.close(); return; }
      status.textContent = error;
      cancel.disabled = false;
      render();
    });
  });
  render();
  return form;
}
