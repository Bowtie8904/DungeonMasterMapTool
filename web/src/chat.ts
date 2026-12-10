import { signed } from './core/util/format';
import { el } from './core/dom';
import { asObject } from './core/util/json';
import type { ChatMessage, RollDetail, RollMessage, RollSource, SystemAnnouncement } from './protocol';
import { usedOptionsView } from './chat-used-options';
import { dualityResult, dualitySucceeds } from './daggerheart/data';
import { sharedJoin, sharedPlural, sharedText } from './daggerheart/text-catalog';
import { isTransferOffer, renderSharedCard, type CancelOfferHandler, type GrabQuantity, type SharedCard, type ToPartyHandler } from './shared-cards';
import { parseRestReport } from './daggerheart/rest-summary';
import { parseDamageReport } from './daggerheart/damage-summary';
import { isDeathMoveReport, parseActionReport } from './daggerheart/action-summary';
import { undyingTexts } from './daggerheart/death';
import { rich } from './daggerheart/rich';
import { isKey } from './keys';
import { tagTeamEventCard, tagTeamRollMarks } from './daggerheart/tag-team-card';
import { groupRollMarks } from './daggerheart/group-action';
import { partyEventCard } from './daggerheart/party-event-card';
import { dieShape, hasDieShape } from './dice-shapes';
import { cssRect, cssViewport } from './ui-scale';
import { presetCardBody, presetNumbersOnly } from './dice-presets/card';
import { itemLinkClaim, linkedLine } from './item-links';
import { DIRECT_DAMAGE_TAG, TAKE_DAMAGE_TAG } from './daggerheart/damage-tags';
import { isPresetCard } from './dice-presets/model';

export type LogEntry = { kind: 'chat'; m: ChatMessage } | { kind: 'roll'; m: RollMessage };
let previewId = 0;

/** What a source preview shows, plus the hovered row in page (viewport) coordinates. */
export interface SourcePreviewRequest {
  source: string;
  name: string;
  text: string;
  detail?: string;
  /** A last muted line, such as how to open the roll breakdown. */
  hint?: string;
  left: number;
  top: number;
  right: number;
  bottom: number;
  /** Shown by keyboard focus: no show delay. */
  focus: boolean;
}

/** One line of a roll breakdown: a contribution (`lines` below its label), a note, or the result. */
export interface RollBreakdownRow {
  label: string;
  /** Smaller lines under the label (dice faces, impacts). */
  lines: string[];
  value: string;
  negative?: boolean;
  /** A note row: label and value read as one sentence ("label: value"). */
  note?: boolean;
  /** The result row. */
  total?: boolean;
  /** The feature this contribution comes from, shown while the row is hovered or focused. */
  source?: RollSource;
}

/** What a roll breakdown shows: the roll's title and total, its formula and one row per contribution. */
export interface RollBreakdownContent {
  title: string;
  total: string;
  formula?: string;
  rows: RollBreakdownRow[];
}

/** A breakdown the DM app shows beside the chat: the content plus the clicked roll area in page (viewport) coordinates. */
export type RollBreakdownRequest = RollBreakdownContent & { left: number; top: number; right: number; bottom: number };

/**
 * Shows source previews (and roll breakdowns) outside the page instead of the in-page panels. The DM app's chat (a 320 px
 * WebView) sets one so they appear beside the chat as native popups, as the native chat did (docs/DM_CHAT.md). Player
 * browsers never set it.
 */
export interface SourcePreviewHost {
  show(request: SourcePreviewRequest): void;
  /** `immediate`: Escape or a click; otherwise the host hides after a short delay (the pointer may move onto the popup). */
  hide(immediate: boolean): void;
  /** Shows a roll breakdown beside the chat until `hideBreakdown`; without it the page shows its own panel. */
  showBreakdown?(request: RollBreakdownRequest): void;
  hideBreakdown?(): void;
}

let previewHost: SourcePreviewHost | null = null;

export function setSourcePreviewHost(host: SourcePreviewHost | null): void {
  previewHost = host;
}

/** Re-exported from `keys.ts` (JavaFX's WebView leaves `KeyboardEvent.key` empty; the helper also matches key codes). */
export { isKey };

type PopoverElement = HTMLElement & { showPopover?: () => void; hidePopover?: () => void };

/**
 * Makes `panel` a manual popover: while shown it is in the browser's top layer, above character sheets, handouts and every
 * other window whatever their z-index or stacking context. Class `open` shows it (also where popovers are unsupported).
 */
function topLayer(panel: HTMLElement): HTMLElement {
  panel.setAttribute('popover', 'manual');
  return panel;
}

function showLayer(panel: HTMLElement): void {
  panel.classList.add('open');
  try { (panel as PopoverElement).showPopover?.(); } catch { /* already shown, or detached */ }
}

function hideLayer(panel: HTMLElement): void {
  panel.classList.remove('open');
  try { (panel as PopoverElement).hidePopover?.(); } catch { /* already hidden, or detached */ }
}

/**
 * Places a shown floating panel for `anchor`: left of the chat sidebar (or of `beside`, such as the open breakdown for one of
 * its rows) when there is room, otherwise below or above the anchor, whichever has more room.
 */
function placePanel(panel: HTMLElement, anchor: HTMLElement, beside?: HTMLElement | null): void {
  const bounds = cssRect(anchor);
  const view = cssViewport();
  const margin = 12;
  const gap = 8;
  const besideEl = beside ?? anchor.closest('.sidebar');
  const sidebarLeft = besideEl ? cssRect(besideEl).left : bounds.left;
  const availableLeft = sidebarLeft - gap - margin;
  if (availableLeft >= 160) {
    const width = Math.min(400, availableLeft);
    panel.style.width = `${width}px`;
    panel.style.maxHeight = `${Math.max(0, Math.min(380, view.height - 2 * margin))}px`;
    panel.style.left = `${sidebarLeft - gap - width}px`;
    const height = cssRect(panel).height;
    panel.style.top = `${Math.max(margin, Math.min(bounds.top, view.height - margin - height))}px`;
  } else {
    const width = Math.max(0, Math.min(400, view.width - 2 * margin));
    const above = Math.max(0, bounds.top - gap - margin);
    const below = Math.max(0, view.height - margin - bounds.bottom - gap);
    const placeBelow = below >= above;
    panel.style.width = `${width}px`;
    panel.style.maxHeight = `${Math.min(380, placeBelow ? below : above)}px`;
    panel.style.left = `${Math.max(margin, Math.min(bounds.left, view.width - width - margin))}px`;
    const height = cssRect(panel).height;
    panel.style.top = `${placeBelow ? bounds.bottom + gap : bounds.top - gap - height}px`;
  }
}

/** Re-shows or hides a row's source preview after its breakdown opened or closed (keyed by the row). */
const previewRefresh = new WeakMap<HTMLElement, () => void>();

function hostedSourcePreview(row: HTMLElement, source: RollSource, host: SourcePreviewHost,
                             control: HTMLElement, detail?: string, hint?: string): HTMLElement {
  if (control === row) {
    row.tabIndex = 0;
    row.setAttribute('aria-label', `${row.textContent}. Source: ${source.name}`);
  }
  row.classList.add('has-source-preview', 'hosted-source-preview');
  const show = (focus: boolean) => {
    if (row.classList.contains('breakdown-open')) return;
    const bounds = row.getBoundingClientRect();
    host.show({ source: source.source, name: source.name, text: source.text, ...(detail ? { detail } : {}), ...(hint ? { hint } : {}),
      left: bounds.left, top: bounds.top, right: bounds.right, bottom: bounds.bottom, focus });
  };
  row.addEventListener('mouseenter', () => show(false));
  row.addEventListener('mouseleave', () => host.hide(false));
  row.addEventListener('mousedown', () => host.hide(true));
  row.addEventListener(control === row ? 'focus' : 'focusin', () => show(true));
  row.addEventListener(control === row ? 'blur' : 'focusout', () => host.hide(false));
  row.addEventListener('keydown', event => {
    if (isKey(event as KeyboardEvent, 'Escape')) host.hide(true);
  });
  previewRefresh.set(row, () => host.hide(true));
  return row;
}

/** A source preview's content: origin line, name, optional detail and the formatted description. */
function sourcePreviewContent(source: RollSource, detail?: string): Array<Node | string> {
  return [el('div', { class: 'shared-source' }, source.source),
    el('strong', {}, source.name), ...(detail ? [el('p', { class: 'source-preview-detail' }, detail)] : []), rich(source.text)];
}

/**
 * Shows `source` while `row` is hovered or focused, in a top-layer panel beside the chat (`hint`: a last muted line; `beside`:
 * the panel to open left of instead of the chat). Escape dismisses it until the row is entered or focused again; an open roll
 * breakdown on the row hides it.
 */
export function sourcePreview(row: HTMLElement, source: RollSource | undefined,
                              control: HTMLElement = row, detail?: string, hint?: string,
                              beside?: () => HTMLElement | null): HTMLElement {
  if (!source) return row;
  if (previewHost) return hostedSourcePreview(row, source, previewHost, control, detail, hint);
  const panel = topLayer(el('div', { class: 'roll-source-preview', role: 'tooltip' },
    ...sourcePreviewContent(source, detail), ...(hint ? [el('p', { class: 'source-preview-hint' }, hint)] : [])));
  if (control === row) {
    row.tabIndex = 0;
    row.setAttribute('aria-label', `${row.textContent}. Source: ${source.name}`);
  }
  panel.id = `roll-source-preview-${++previewId}`;
  control.setAttribute('aria-describedby', panel.id);
  row.classList.add('has-source-preview');
  let hovered = false;
  let focused = false;
  const update = () => {
    if ((hovered || focused) && !row.classList.contains('source-preview-dismissed') && !row.classList.contains('breakdown-open')) {
      showLayer(panel);
      placePanel(panel, row, beside?.());
    } else {
      hideLayer(panel);
    }
  };
  const enter = (focus: boolean) => {
    if (focus) focused = true; else hovered = true;
    row.classList.remove('source-preview-dismissed');
    update();
  };
  row.addEventListener('mouseenter', () => enter(false));
  row.addEventListener('mouseleave', () => { hovered = false; update(); });
  row.addEventListener(control === row ? 'focus' : 'focusin', () => enter(true));
  row.addEventListener(control === row ? 'blur' : 'focusout', () => { focused = false; update(); });
  row.addEventListener('keydown', event => {
    if (!isKey(event, 'Escape')) return;
    row.classList.add('source-preview-dismissed');
    update();
  });
  previewRefresh.set(row, update);
  row.append(panel);
  return row;
}

/** A chat action button with its source feature shown on hover and focus (nothing without source text). */
export function actionPreview(button: HTMLButtonElement, source: RollSource | undefined): HTMLElement {
  if (!source?.text?.trim()) return button;
  const detail = button.title;
  if (detail) button.setAttribute('data-chat-action-detail', detail);
  button.title = '';
  const anchor = el('div', { class: 'action-source-anchor' }, button);
  sourcePreview(anchor, source, button, detail.trim() === source.name.trim() ? undefined : detail);
  if (button.disabled) {
    anchor.tabIndex = 0;
    anchor.setAttribute('aria-label', `${button.textContent}. Unavailable`);
    anchor.setAttribute('aria-describedby', button.getAttribute('aria-describedby')!);
  }
  return anchor;
}

/**
 * The in-page breakdown panel: title, total, close button, formula and rows. Hovering or focusing a row with its own source
 * opens that source as a card left of the breakdown, as the DM app does.
 */
function breakdownPanel(content: RollBreakdownContent, close: () => void): HTMLElement {
  let panel: HTMLElement | null = null;
  const closeButton = el('button', { type: 'button', class: 'roll-breakdown-close' }, '×');
  closeButton.setAttribute('aria-label', sharedText('chat.roll.breakdownClose'));
  closeButton.addEventListener('click', close);
  const rows = content.rows.map(row => {
    if (row.note) return el('div', { class: 'roll-detail roll-note' }, el('span', {}, row.label), el('span', {}, row.value));
    const line = el('div', { class: `roll-detail${row.total ? ' roll-detail-total' : ''}${row.source ? ' has-row-source' : ''}` },
      el('div', { class: 'roll-detail-source' }, el('span', {}, row.label), ...row.lines.map(text => el('small', {}, text))),
      el('strong', { class: row.negative ? 'negative' : '' }, row.value));
    return row.source ? sourcePreview(line, row.source, line, undefined, undefined, () => panel) : line;
  });
  panel = topLayer(el('div', { class: 'roll-breakdown', role: 'dialog' },
    el('div', { class: 'roll-breakdown-head' }, el('span', { class: 'roll-breakdown-title' }, content.title),
      el('strong', { class: 'roll-breakdown-sum' }, content.total), closeButton),
    ...(content.formula ? [el('div', { class: 'roll-formula' }, content.formula)] : []), ...rows));
  panel.setAttribute('aria-label', `${sharedText('chat.roll.breakdown')}: ${content.title}`);
  return panel;
}

/** The roll area whose breakdown is open (at most one). */
let openBreakdown: { area: HTMLElement; close(focus: boolean): void; place(): void } | null = null;
const breakdownOpeners = new WeakMap<HTMLElement, () => void>();
let breakdownListeners = false;

/** Closes the open roll breakdown, if any (`focus`: back to its roll, as after Escape). */
export function closeRollBreakdown(focus = false): void {
  openBreakdown?.close(focus);
}

/** Opens the breakdown of a roll area (`.roll-area`): a re-rendered card keeps the breakdown its old card had open. */
export function openRollBreakdown(area: Element | null): void {
  if (area) breakdownOpeners.get(area as HTMLElement)?.();
}

function listenForBreakdownDismissal(): void {
  if (breakdownListeners || typeof document.addEventListener !== 'function') return;
  breakdownListeners = true;
  document.addEventListener('click', event => {
    const target = event.target as Node | null;
    if (openBreakdown && !(target && openBreakdown.area.contains(target))) openBreakdown.close(false);
  });
  document.addEventListener('keydown', event => {
    if (openBreakdown && isKey(event, 'Escape')) openBreakdown.close(true);
  });
  // The chat scrolled (a new message, the reader): the panel follows its roll; scrolling inside the panel leaves it.
  document.addEventListener('scroll', event => {
    const target = event.target as Node | null;
    if (openBreakdown && !(target && openBreakdown.area.contains(target))) openBreakdown.place();
  }, true);
  if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') window.addEventListener('resize', () => openBreakdown?.place());
}

/**
 * Makes `area` (a roll card's dice and result, or an action card's roll strip) the roll's one target: hover or focus shows
 * `source`, a click or Enter/Space opens `content` beside the chat until a second click, Escape, its close button or a click
 * elsewhere. Without `content` (a secret roll) only the source preview remains.
 */
function rollArea(area: HTMLElement, content: RollBreakdownContent | null, source: RollSource | undefined): HTMLElement {
  sourcePreview(area, source, area, undefined, content ? sharedText('chat.roll.breakdownHint') : undefined);
  if (!content) return area;
  area.classList.add('roll-area');
  area.tabIndex = 0;
  area.setAttribute('role', 'button');
  area.setAttribute('aria-haspopup', 'dialog');
  area.setAttribute('aria-expanded', 'false');
  area.setAttribute('aria-label', `${content.title}${content.total ? `: ${content.total}` : ''}${source ? `. Source: ${source.name}` : ''}`);
  const host = previewHost?.showBreakdown ? previewHost : null;
  let panel: HTMLElement | null = null;
  const place = () => {
    if (host) {
      const bounds = area.getBoundingClientRect();
      host.showBreakdown!({ ...content, left: bounds.left, top: bounds.top, right: bounds.right, bottom: bounds.bottom });
    } else if (panel) {
      placePanel(panel, area);
    }
  };
  const close = (focus: boolean) => {
    if (openBreakdown?.area !== area) return;
    openBreakdown = null;
    area.classList.remove('breakdown-open');
    area.setAttribute('aria-expanded', 'false');
    if (host) host.hideBreakdown?.();
    else if (panel) {
      // A row's source card is a popover of its own: it does not close with the breakdown.
      for (const card of Array.from(panel.querySelectorAll<HTMLElement>('.roll-source-preview.open'))) hideLayer(card);
      hideLayer(panel);
    }
    if (focus && area.isConnected) area.focus();
    previewRefresh.get(area)?.();
  };
  const open = () => {
    if (openBreakdown?.area === area) return;
    openBreakdown?.close(false);
    listenForBreakdownDismissal();
    area.classList.add('breakdown-open');
    area.setAttribute('aria-expanded', 'true');
    previewRefresh.get(area)?.();
    if (!host) {
      panel ??= breakdownPanel(content, () => close(true));
      if (!panel.parentElement) area.append(panel);
      showLayer(panel);
    }
    openBreakdown = { area, close, place };
    place();
  };
  breakdownOpeners.set(area, open);
  const toggle = () => { if (openBreakdown?.area === area) close(false); else open(); };
  area.addEventListener('click', event => {
    const target = event.target as Node | null;
    // Clicks inside the open panel (a DOM child of the area) and finished text selections leave it as it is.
    if (panel && target && panel.contains(target)) return;
    if ((globalThis as { getSelection?: () => Selection | null }).getSelection?.()?.toString()) return;
    toggle();
  });
  area.addEventListener('keydown', event => {
    if (event.target !== area || !(isKey(event, 'Enter') || isKey(event, ' '))) return;
    event.preventDefault();
    toggle();
  });
  return area;
}

export function keptRolls(expression: string, rolls: number[]): boolean[] {
  const kept = rolls.map(() => true);
  let index = 0;
  for (const match of expression.matchAll(/(\d*)d\d+(?:k([hl])(\d+))?/gi)) {
    const count = Number(match[1] || 1);
    if (match[2]) {
      const low = match[2].toLowerCase() === 'l';
      const indices = Array.from({ length: Math.min(count, rolls.length - index) }, (_, n) => index + n);
      indices.sort((a, b) => (low ? Math.abs(rolls[a]) - Math.abs(rolls[b]) : Math.abs(rolls[b]) - Math.abs(rolls[a])) || a - b);
      for (const n of indices.slice(Number(match[3]))) kept[n] = false;
    }
    index += count;
  }
  return kept;
}

/** Historical messages and older hosts have dice and a formula, but no named sheet sources. */
export function rollDetails(m: RollMessage): RollDetail[] {
  if (m.breakdown?.length) return m.breakdown;
  const rolls = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  let index = 0;
  const details: RollDetail[] = [];
  const doubled = m.expression.startsWith('(') && m.expression.endsWith(')*2');
  const formula = doubled ? m.expression.slice(1, -3) : m.expression;
  for (const match of formula.matchAll(/([+-]?)(?:(\d*)d(\d+)(?:k[hl](\d+))?|(\d+))/gi)) {
    const expression = match[0];
    if (match[3]) {
      const count = Number(match[2] || 1);
      const values = rolls.slice(index, index + count);
      if (m.kind === 'duality' && index === 0 && count === 2 && Number(match[3]) === 12) {
        details.push({ label: sharedText('roll.breakdown.hopeDie'), expression: '1d12', rolls: values.slice(0, 1), total: values[0] ?? 0 });
        details.push({ label: sharedText('roll.breakdown.fearDie'), expression: '1d12', rolls: values.slice(1, 2), total: values[1] ?? 0 });
      } else {
        const advantage = m.kind === 'duality' && index === 2 && count === 1 && Number(match[3]) === 6;
        details.push({
          label: advantage ? sharedText(match[1] === '-' ? 'roll.breakdown.disadvantage' : 'roll.breakdown.advantage')
            : sharedPlural('roll.breakdown.dice', count, { dice: `${count}d${match[3]}` }),
          expression, rolls: values,
          total: values.reduce((n, v, i) => n + (keptRolls(expression, values)[i] ? v : 0), 0),
        });
      }
      index += count;
    } else {
      details.push({ label: sharedText('roll.breakdown.modifier'), expression, rolls: [], total: Number(expression) });
    }
  }
  return doubled ? details.map((d) => ({ ...d, expression: `(${d.expression})*2`, total: d.total * 2 })) : details;
}

/** A DM secret roll with its real values (`secretReal`, DM chat page only) is drawn like an open roll, with a note. */
function revealedSecret(m: RollMessage): RollMessage | null {
  const real = m.secret === true ? m.secretReal : undefined;
  return real && typeof real === 'object'
    ? { ...m, expression: real.expression, rolls: real.rolls, total: real.total, secret: false, ...real.preset && { preset: real.preset } } : null;
}

/** An open duality roll's outcome (crit, hope or fear) and, when it had a difficulty, whether it succeeded. */
function dualityOutcome(m: RollMessage): { outcome: string; success?: boolean } | null {
  if (m.secret === true || (m.kind !== 'duality' && m.deathMove !== 'risk')) return null;
  const rolls = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  if (rolls.length < 2) return null;
  const result = dualityResult(rolls, m.total);
  const outcome = m.deathResult?.outcome ?? (result.outcome === 'crit' ? 'crit' : (m.outcome ?? result.outcome));
  return typeof m.difficulty === 'number' ? { outcome, success: dualitySucceeds(result, m.difficulty) } : { outcome };
}

/**
 * A roll card's state classes: gold `critical-roll`, else green `roll-success` / red `roll-failure` against a difficulty,
 * plus `with-hope` / `with-fear`, which colours the die that decided the roll.
 */
const rollTags = (m: RollMessage): string[] => m.source?.split(',') ?? [];

/** A player's open damage roll every player can take (a thrown potion's damage). */
function isTakeableDamage(m: RollMessage): boolean {
  const tags = rollTags(m);
  return m.fromId !== 'dm' && m.secret !== true && m.kind !== 'duality' && tags.includes('damage') && tags.includes(TAKE_DAMAGE_TAG);
}

/**
 * A damage roll players can take: the GM made it from an adversary statblock (host `AdversaryDamageRoll`), or a player's
 * damage roll tagged TAKE_DAMAGE_TAG. Both are drawn as adversary damage cards.
 */
export function isAdversaryDamage(m: RollMessage): boolean {
  return m.fromId === 'dm' && m.secret !== true && m.kind !== 'duality' && rollTags(m).includes('damage') || isTakeableDamage(m);
}

/**
 * The damage a player can take from a GM's adversary damage roll or a takeable player damage roll: an open card's total and
 * type (`direct` when it is direct damage), or a GM secret roll's hidden `takeDamage` values (never shown on its masked card).
 * `secret` marks the latter, whose button must not name the amount.
 */
export function adversaryDamageTaken(m: RollMessage): { damage: number; type: 'physical' | 'magic'; secret: boolean; direct?: true } | null {
  if (isTakeableDamage(m)) return { damage: m.total, type: rollTags(m).includes('magicdamage') ? 'magic' : 'physical', secret: false,
    ...rollTags(m).includes(DIRECT_DAMAGE_TAG) && { direct: true } };
  if (isAdversaryDamage(m)) return { damage: m.total, type: m.damageType === 'magic' ? 'magic' : 'physical', secret: false };
  const take = m.fromId === 'dm' && m.secret === true ? m.takeDamage : undefined;
  if (!take || typeof take.damage !== 'number' || !Number.isFinite(take.damage)) return null;
  return { damage: take.damage, type: take.damageType === 'magic' ? 'magic' : 'physical', secret: true };
}

function rollCardClasses(roll: RollMessage): string {
  if (isAdversaryDamage(roll)) return ' adversary-damage';
  const shown = revealedSecret(roll) ?? roll;
  if (shown.secret !== true && isPresetCard(shown.preset)) return ' dice-preset-report';
  const result = dualityOutcome(revealedSecret(roll) ?? roll);
  if (!result) return '';
  if (result.outcome === 'crit') return ' critical-roll';
  const state = result.success === undefined ? '' : result.success ? ' roll-success' : ' roll-failure';
  return `${state}${result.outcome === 'hope' || result.outcome === 'fear' ? ` with-${result.outcome}` : ''}`;
}

/** A die tile's face: its standard shape with the value on it, or (other dice) just the value. */
function dieFace(sides: number, value: HTMLElement): HTMLElement {
  const shape = dieShape(sides);
  return shape ? el('span', { class: `die-face d${sides}` }, shape, value) : value;
}

/** A roll card's title: the roll's label, else its kind (texts.json `roll.title.*`), marked as a reaction roll. */
function rollTitle(m: RollMessage, secret: boolean, duality: boolean): string {
  const title = m.label ?? sharedText(secret ? 'roll.title.secret' : duality ? 'roll.title.duality' : 'roll.title.dice');
  return m.source?.split(',').includes('reaction') ? sharedText('roll.title.reaction', { title }) : title;
}

/** A roll card's title; an adversary damage roll's damage type is tagged beside it. */
function rollTitleRow(m: RollMessage, title: string): HTMLElement {
  const damageType = isTakeableDamage(m) ? adversaryDamageTaken(m)?.type
    : isAdversaryDamage(m) && (m.damageType === 'physical' || m.damageType === 'magic') ? m.damageType : undefined;
  return el('div', { class: `roll-title${damageType ? ' with-tag' : ''}` }, title,
    ...damageType ? [el('span', { class: `damage-tag ${damageType}` }, sharedText(`chat.adversaryDamage.type.${damageType}`))] : []);
}

/**
 * A roll card's body. A dice preset roll is a special message (dice-presets/card.ts): its name as the headline, then its
 * report or its rows' results; a preset of numbers alone without a report is drawn as an ordinary roll titled with its name.
 */
function rollBody(roll: RollMessage, viewer: string): HTMLElement {
  const revealed = revealedSecret(roll);
  const m = revealed ?? roll;
  if (m.secret === true || !isPresetCard(m.preset)) return rollContent(roll);
  const preset = m.preset;
  if (presetNumbersOnly(preset)) {
    return rollContent({ ...roll, label: preset.name });
  }
  const body = presetCardBody(preset, revealed ? undefined : itemLinkClaim(roll, viewer));
  if (revealed) body.append(el('p', { class: 'roll-secret-note' }, sharedText('chat.roll.secretNote')));
  return body;
}

function rollContent(roll: RollMessage): HTMLElement {
  const revealed = revealedSecret(roll);
  const m = revealed ?? roll;
  const secret = m.secret === true;
  const details = rollDetails(m);
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  const kept = secret ? values.map(() => true) : keptRolls(m.expression, values);
  const duality = !secret && (m.kind === 'duality' || m.deathMove === 'risk') && values.length >= 2;
  const dice = el('div', { class: 'roll-dice' });
  let index = 0;
  for (const detail of details) {
    const sides: string[] = [];
    for (const match of detail.expression.matchAll(/(\d*)d(\d+)(?:k[hl]\d+)?/gi)) {
      const count = Math.min(Number(match[1] || 1), detail.rolls.length - sides.length);
      for (let i = 0; i < count; i++) sides.push(match[2]);
    }
    for (const [i, value] of detail.rolls.entries()) {
      const n = index++;
      if (duality && n > 1) continue;
      const name = duality ? sharedText(n === 0 ? 'roll.die.hope' : 'roll.die.fear') : `d${sides[i] ?? '?'}`;
      const discarded = kept[n] === false;
      const shown = secret ? '?' : String(value);
      const dieSides = duality ? 12 : Number(sides[i]);
      const shaped = hasDieShape(dieSides);
      const tile = el('span', { class: `roll-die${shaped ? ' shaped' : ''}${discarded ? ' discarded' : ''}${duality ? (n === 0 ? ' hope' : ' fear') : ''}${secret ? ' secret' : ''}`, title: secret ? `${name}: secret` : `${detail.label}: ${value}${discarded ? ' (discarded)' : ''}` },
        ...shaped ? [dieFace(dieSides, el('strong', {}, shown)), el('span', { class: 'roll-die-name' }, name)]
          : [el('span', { class: 'roll-die-name' }, name), el('strong', {}, shown)]);
      tile.setAttribute('aria-label', `${name}: ${secret ? 'secret' : value}${discarded ? ' (discarded)' : ''}`);
      dice.append(tile);
    }
  }
  const doubled = !secret && m.expression.startsWith('(') && m.expression.endsWith(')*2');
  const modifier = m.total / (doubled ? 2 : 1) - (duality ? values[0] + values[1] : values.reduce((n, v, i) => n + (kept[i] ? v : 0), 0));
  const total = secret ? '?' : String(m.total);
  const equation = el('div', { class: 'roll-equation' }, dice,
    ...(secret ? [] : [el('span', { class: `roll-modifier${modifier < 0 ? ' negative' : ''}`, title: sharedText(duality ? 'chat.roll.combinedModifiersDice' : 'chat.roll.combinedModifiers') }, signed(modifier))]),
    ...(doubled ? [el('span', { class: 'roll-modifier', title: sharedText('chat.roll.doubledTitle') }, sharedText('chat.roll.doubledBadge'))] : []),
    el('span', { class: 'roll-equals' }, '='),
    el('div', { class: 'roll-total' }, el('span', {}, sharedText('chat.roll.total')), el('strong', {}, total)));
  const title = rollTitle(m, secret || !!revealed, duality);
  const area = el('div', { class: 'roll-summary' }, rollTitleRow(m, title), equation);
  const body = el('div', { class: 'roll-body' }, area);
  if (revealed) area.append(el('p', { class: 'roll-secret-note' }, sharedText('chat.roll.secretNote')));
  if (secret) {
    rollArea(area, null, m.rollSource);
    return body;
  }
  if (duality) {
    const { outcome, success } = dualityOutcome(m) ?? { outcome: dualityResult(values, m.total).outcome };
    const badges = el('div', { class: 'roll-outcomes' }, el('span', { class: `roll-outcome ${outcome}` }, sharedText(`roll.outcome.${outcome}`)));
    if (typeof m.difficulty === 'number' && success !== undefined) {
      badges.append(el('span', { class: `roll-outcome ${success ? 'success' : 'failure'}` },
        sharedText(success ? 'roll.difficulty.success' : 'roll.difficulty.failure', { difficulty: m.difficulty })));
    }
    groupRollMarks(m, badges);
    // A roll that worked on a potion: how far its countdown moved ("countdown 2 → 0, brewed").
    const progress = m.projectProgress;
    if (progress && typeof progress.before === 'number' && typeof progress.after === 'number')
      badges.append(el('span', { class: 'roll-outcome' }, sharedText(progress.after === 0 ? 'potion.progress.brewed' : 'potion.progress',
        { potion: progress.name, before: progress.before, after: progress.after })));
    area.append(badges, ...tagTeamRollMarks(m, badges));
    // A converted roll names the conversion by its source's title (`undyingTexts`; stored rolls keep their old wording).
    if (m.deathResult) area.append(el('p', { class: 'muted' }, [
      sharedText('chat.roll.deathResult', { hope: m.deathResult.adjustedHope, bonus: signed(m.deathResult.bonus), budget: m.deathResult.budget }),
      ...m.deathResult.converted ? [undyingTexts(m).title] : [], ...m.deathResult.claimed ? [sharedText('chat.roll.recoveryResolved')] : [],
    ].join(sharedJoin('chat.roll.deathPartsJoin'))));
  }
  if (m.featureRoll) {
    area.append(el('div', { class: 'roll-feature-result' }, m.featureRoll.consequence));
  }
  const rows: RollBreakdownRow[] = details.flatMap(d => {
    const ownNote = (note: { label: string }) => d.label === note.label || d.label.startsWith(`${note.label}:`);
    const source = d.rollSource ?? (m.rollSource && (d.label === m.rollSource.name || d.label.startsWith(`${m.rollSource.name} damage`))
      ? m.rollSource : undefined);
    return [{
      label: d.label,
      lines: [...(d.rolls.length ? [sharedText('chat.roll.dice', { expression: d.expression.replace(/^\+/, ''), faces: d.rolls.join(sharedJoin('chat.roll.facesJoin')) })] : []),
        ...(d.notes ?? []).filter(ownNote).map(note => note.impact)],
      value: signed(d.total), negative: d.total < 0, ...(source ? { source } : {}),
    }, ...(d.notes ?? []).filter(note => !ownNote(note)).map(note => ({ label: note.label, lines: [], value: note.impact, note: true }))];
  });
  rows.push({ label: sharedText('chat.roll.result'), lines: [], value: total, total: true });
  rollArea(area, { title, total, formula: m.expression, rows }, m.rollSource);
  return body;
}

/** One roll an automation batch committed with its action: label, dice and the client-trusted total. */
interface AutomationRoll { label: string; dice: Array<{ face: number; sides: number; kept: boolean }>; total: number }

function automationRoll(operation: Record<string, unknown>): AutomationRoll | null {
  const roll = asObject(asObject(operation.roll)?.roll);
  if (!roll || typeof roll.total !== 'number' || !Number.isFinite(roll.total)) return null;
  const text = (value: unknown) => typeof value === 'string' && value.trim() ? value : undefined;
  const label = operation.type === 'chatRoll' || operation.type === 'roll' ? text(operation.label) ?? sharedText('chat.rolls.roll')
    : operation.type === 'damageRoll' ? text(operation.damageType) ? sharedText('chat.rolls.typedDamage', { type: text(operation.damageType) }) : sharedText('chat.rolls.damage')
    : operation.type === 'table' ? text(operation.text) ?? sharedText('chat.rolls.table')
    : operation.type === 'editDice' ? sharedText('chat.rolls.changedDice')
    : operation.type === 'requestRoll' ? sharedText('chat.rolls.requested') : undefined;
  if (!label) return null;
  const dice = (Array.isArray(roll.dice) ? roll.dice : []).flatMap(die => {
    const item = asObject(die);
    return item && typeof item.face === 'number' && typeof item.sides === 'number'
      ? [{ face: item.face, sides: item.sides, kept: item.kept !== false }] : [];
  });
  return { label, dice, total: roll.total };
}

/**
 * The rolls an automation batch committed with an action report (`automationRolls`): a compact strip (label, dice, total)
 * that works like a roll card, with `source` on hover and the dice faces in a breakdown on click.
 */
export function automationRollsView(operations: ChatMessage['automationRolls'], source?: RollSource,
                                    title = sharedText('chat.rolls.summary')): HTMLElement | null {
  const rolls = (Array.isArray(operations) ? operations : []).flatMap(operation => {
    const roll = asObject(operation) && automationRoll(operation);
    return roll ? [roll] : [];
  });
  if (!rolls.length) return null;
  const strip = el('div', { class: 'roll-strip automation-rolls' }, ...rolls.map(roll => {
    const row = el('div', { class: 'roll-strip-row' }, el('span', { class: 'roll-strip-label' }, roll.label),
      ...roll.dice.map(die => {
        const shape = dieShape(die.sides);
        const tile = el('span', { class: `roll-strip-die${shape ? ` shaped d${die.sides}` : ''}${die.kept ? '' : ' discarded'}`, title: `d${die.sides}: ${die.face}` },
          ...shape ? [shape, el('span', {}, String(die.face))] : [String(die.face)]);
        tile.setAttribute('aria-label', `d${die.sides}: ${die.face}${die.kept ? '' : ' (dropped)'}`);
        return tile;
      }));
    if (roll.dice.length) row.append(el('span', { class: 'roll-equals' }, '='));
    row.append(el('strong', { class: 'roll-strip-total' }, String(roll.total)));
    return row;
  }));
  const rows: RollBreakdownRow[] = rolls.map(roll => ({
    label: roll.label, value: String(roll.total),
    lines: roll.dice.length ? [`[${roll.dice.map(die => `d${die.sides}: ${die.face}${die.kept ? '' : ' (dropped)'}`).join(', ')}]`] : [],
  }));
  const total = rolls.length === 1 ? String(rolls[0].total) : '';
  return rollArea(strip, { title, total, rows }, source);
}

/** The banner text key of each host announcement (DM-sent, public chat messages only). */
const SYSTEM_BANNERS: Record<SystemAnnouncement, string> = {
  sceneEnd: 'chat.banner.sceneEnded',
  newSession: 'chat.banner.newSession',
  shortRestFear: 'chat.banner.shortRest',
  longRestFear: 'chat.banner.longRest',
};

export function renderLogEntry(e: LogEntry, playerId: string, onGrab?: (card: SharedCard, quantity: GrabQuantity) => Promise<void>,
                               onError?: (message: string) => void,
                               rollActions?: (m: RollMessage | ChatMessage) => HTMLElement | null, onToParty?: ToPartyHandler,
                               onCancelOffer?: CancelOfferHandler): HTMLElement {
  const m = e.m;
  const time = new Date(m.ts).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  const sender = m.fromId === 'dm' ? sharedText('chat.gmName') : m.from;
  const initial = sender.slice(0, 1).toUpperCase();
  const hasPortrait = m.fromId !== 'dm' && m.fromArtwork && /^\/a\/[a-zA-Z0-9_-]+\.img$/.test(m.fromArtwork);
  const avatar = el('span', { class: 'message-avatar' }, ...(hasPortrait ? [] : [initial]));
  avatar.setAttribute('aria-hidden', 'true');
  if (hasPortrait) {
    const portrait = el('img', { src: m.fromArtwork, alt: '' });
    portrait.addEventListener('error', () => { portrait.remove(); avatar.append(initial); });
    avatar.append(portrait);
  }
  const header = el('header', { class: 'message-header' },
    avatar,
    el('strong', { class: 'message-sender' }, sender),
    el('time', { dateTime: new Date(m.ts).toISOString(), title: new Date(m.ts).toLocaleString() }, time));
  const system = e.kind === 'chat' && !m.toId && m.fromId === 'dm' && e.m.system && Object.prototype.hasOwnProperty.call(SYSTEM_BANNERS, e.m.system) ? e.m.system : null;
  const emote = e.kind === 'chat' && e.m.emote === true;
  const helpAlly = e.kind === 'chat' && !m.toId ? e.m.helpAlly : null;
  const partyEvent = e.kind === 'chat' && !m.toId ? e.m.partyEvent : undefined;
  const plainChat = e.kind === 'chat' && !m.toId && !e.m.sharedCard && !system && !emote && !helpAlly && !partyEvent;
  const report = plainChat ? parseRestReport(e.m.text) : null;
  const damage = plainChat && !report ? parseDamageReport(e.m.text) : null;
  const action = plainChat && !report && !damage ? parseActionReport(e.m.text) : null;
  const reaction = e.kind === 'chat' && plainChat && !report && !damage && !action && e.m.reactionPrompt ? e.m.reactionPrompt : null;
  const groupPrompt = e.kind === 'chat' && plainChat && m.fromId === 'dm' && !report && !damage && !action && e.m.groupActionPrompt ? e.m.groupActionPrompt : null;
  const transferOffer = e.kind === 'chat' && e.m.sharedCard && isTransferOffer(e.m.sharedCard) ? e.m.sharedCard : null;
  // A report line (`line`: its index in the message text) with the message's item links, claimable by the reporting player.
  const reportLine = (text: string, line: number): Array<string | HTMLElement> => e.kind === 'chat'
    ? linkedLine(text, line, e.m.itemLinks, itemLinkClaim(e.m, playerId)) : [text];
  const card = el('article', { class: `entry${e.kind === 'roll' ? ' roll' : ''}${e.kind === 'roll' ? rollCardClasses(e.m) : ''}${report ? ' rest-report' : ''}${damage ? ' damage-report' : ''}${action ? ' action-report' : ''}${reaction ? ' reaction-report' : ''}${groupPrompt ? ' group-action-report' : ''}${system ? ' system-report' : ''}${helpAlly ? ' help-ally-report' : ''}${partyEvent ? ' party-report' : ''}${transferOffer ? ' transfer-report' : ''}${m.toId ? ' whisper' : ''}${emote ? ' emote' : ''}` }, header);
  if (e.kind === 'chat' && e.m.tagTeamEvent && !m.toId) return tagTeamEventCard(card, e.m.tagTeamEvent, e.m.actorId);
  if (partyEvent) return partyEventCard(card, partyEvent, sender);
  const recipient = m.toId ? el('div', { class: 'message-recipient' }, el('span', { class: 'whisper-label' },
    sharedText('chat.whisperTo', { recipient: m.toId === 'dm' ? sharedText('chat.gmName') : m.to ?? (m.toId === playerId ? sharedText('chat.whisperYou') : m.toId) }))) : null;
  if (transferOffer) {
    // A transfer offer is a message of its own like the other special messages: its banner first, then the whisper line.
    // The viewer's own offer shows "Cancel offer" in place of Grab.
    card.append(renderSharedCard(transferOffer, onGrab, onError, onToParty, m.fromId === playerId ? onCancelOffer : undefined,
      { recipient, wrapEntry: item => sourcePreview(item, m.rollSource) }));
    return card;
  }
  if (recipient) card.append(recipient);
  if (system && e.kind === 'chat') {
    const lines = e.m.text.split('\n');
    card.append(el('div', { class: 'system-banner' }, el('strong', {}, sharedText(SYSTEM_BANNERS[system]))),
      el('div', { class: 'rest-subtitle' }, lines[1] ?? ''),
      el('ul', { class: 'rest-moves' }, ...lines.slice(2).map((l: string) => el('li', {}, l.replace(/^• /, '')))));
    return card;
  }
  if (helpAlly) {
    card.append(
      el('div', { class: 'help-ally-banner' }, el('strong', {}, sharedText('chat.banner.helpAlly')), el('span', {}, sharedText('help.card.die', { die: helpAlly.die }))),
      el('div', { class: 'help-ally-pair' }, el('strong', {}, helpAlly.helper), el('span', { class: 'help-ally-arrow', ariaHidden: 'true' }, '→'), el('strong', {}, helpAlly.ally)),
      el('div', { class: 'help-ally-details' },
        el('span', {}, helpAlly.feature ?? sharedText('help.card.standard')),
        el('span', {}, helpAlly.hopeSpent ? sharedText('help.card.hopeSpent', { amount: helpAlly.hopeSpent }) : sharedText('help.card.noHope')),
        ...(helpAlly.spellcastOnly ? [el('span', {}, sharedText('help.card.spellcastOnly'))] : [])),
      ...(helpAlly.evasion ? [el('div', { class: 'help-ally-bonus' }, sharedText('help.helperArmor', { amount: helpAlly.evasion }))] : []));
    return card;
  }
  if (report) {
    card.append(el('div', { class: 'rest-banner' },
      el('strong', {}, sharedText(report.kind === 'long' ? 'chat.banner.longRest' : 'chat.banner.shortRest'))),
    el('div', { class: 'rest-subtitle' }, report.subtitle),
    el('ul', { class: 'rest-moves' }, ...report.lines.map((l, i) => el('li', {}, ...reportLine(l, i + 2)))));
    if (e.kind === 'chat' && rollActions && (e.m.restDice?.length || e.m.actionBenefits)) {
      const actions = rollActions(e.m);
      if (actions) card.append(actions);
    }
    return card;
  }
  if (damage) {
    card.append(el('div', { class: 'damage-banner' }, el('strong', {}, sharedText('chat.banner.damageTaken')), el('span', { class: `damage-tag ${damage.type}` }, damage.type)),
    el('div', { class: 'damage-hero' },
      el('div', { class: `damage-hp${damage.hp ? '' : ' none'}` },
        el('strong', {}, damage.hp ? `−${damage.hp}` : '0'), el('span', {}, sharedText('chat.damage.hpMarked'))),
      el('div', { class: 'damage-facts' },
        el('div', { class: 'damage-name' }, damage.name),
        el('div', { class: 'damage-amount' }, String(damage.input),
          ...(damage.damage !== damage.input ? [el('span', { class: 'damage-arrow' }, ' → '), el('strong', {}, String(damage.damage))] : []),
          ` ${sharedText('chat.damage.word')}`),
        // A negated hit is styled by the same damage.negated text its report shows.
        el('span', { class: `damage-severity${damage.severity === sharedText('damage.negated') ? ' negated' : ''}` }, damage.severity))));
    if (damage.lines.length) card.append(el('ul', { class: 'damage-lines' }, ...damage.lines.map((l) => el('li', {}, l))));
    return card;
  }
  if (action) {
    card.append(el('div', { class: 'action-banner' }, el('strong', {}, e.kind === 'chat' && isDeathMoveReport(e.m, action.title) ? sharedText('chat.banner.deathMove')
      : sharedText(e.kind === 'chat' && e.m.potionBrewed ? 'chat.banner.potionBrewed' : 'chat.banner.actionUsed'))),
      sourcePreview(el('div', { class: 'action-title' }, action.title), m.rollSource),
      el('ul', { class: 'action-lines' }, ...action.lines.map((l, i) => el('li', {}, ...reportLine(l, i + 3)))));
    const rolls = e.kind === 'chat' ? automationRollsView(e.m.automationRolls, m.rollSource, action.title) : null;
    if (rolls) card.append(rolls);
    if (e.kind === 'chat' && e.m.actionBenefits && rollActions) {
      const actions = rollActions(e.m);
      if (actions) card.append(actions);
    }
    return card;
  }
  if (groupPrompt && e.kind === 'chat') {
    card.append(el('div', { class: 'reaction-banner group-action-banner' }, sharedText('chat.groupActionPrompt', { trait: groupPrompt.trait })));
    if (rollActions) {
      const actions = rollActions(e.m);
      if (actions) card.append(actions);
    }
    return card;
  }
  if (reaction && e.kind === 'chat') {
    card.append(el('div', { class: 'reaction-banner' }, sharedText('chat.reactionPrompt', { trait: reaction.trait })));
    if (rollActions) {
      const actions = rollActions(e.m);
      if (actions) card.append(actions);
    }
    return card;
  }
  // Players see an adversary damage card's title only; its statblock text stays the GM's hover preview.
  card.append(e.kind === 'roll' ? rollBody(playerId !== 'dm' && isAdversaryDamage(e.m) ? { ...e.m, rollSource: undefined } : e.m, playerId) : e.m.sharedCard
    ? sourcePreview(renderSharedCard(e.m.sharedCard, onGrab, onError, onToParty), m.rollSource)
    : sourcePreview(el('div', { class: 'message-text' }, e.m.text), m.rollSource));
  const used = e.kind === 'roll' && !isPresetCard((revealedSecret(e.m) ?? e.m).preset) ? usedOptionsView(e.m, sourcePreview) : null;
  if (used) card.append(used);
  if (rollActions && (e.kind === 'roll' || e.m.actionBenefits || e.m.reactionPrompt)) {
    const actions = rollActions(e.m);
    if (actions) card.append(actions);
  }
  return card;
}
