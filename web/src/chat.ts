import { el } from './login';
import type { ChatMessage, RollDetail, RollMessage, RollSource } from './protocol';
import { dualityResult, dualitySucceeds, signed } from './daggerheart/data';
import { sharedJoin, sharedPlural, sharedText } from './daggerheart/text-catalog';
import { renderSharedCard, type GrabQuantity, type SharedCard } from './shared-cards';
import { parseRestReport } from './daggerheart/rest-summary';
import { parseDamageReport } from './daggerheart/damage-summary';
import { isDeathMoveReport, parseActionReport } from './daggerheart/action-summary';
import { undyingTexts } from './daggerheart/death';
import { rich } from './daggerheart/rich';

export type LogEntry = { kind: 'chat'; m: ChatMessage } | { kind: 'roll'; m: RollMessage };
let previewId = 0;

/** What a source preview shows, plus the hovered row in page (viewport) coordinates. */
export interface SourcePreviewRequest {
  source: string;
  name: string;
  text: string;
  detail?: string;
  left: number;
  top: number;
  right: number;
  bottom: number;
  /** Shown by keyboard focus: no show delay. */
  focus: boolean;
}

/**
 * Shows source previews outside the page instead of the in-page panel. The DM app's chat (a 320 px WebView) sets one so
 * the preview appears beside the chat as a native popup, as the native chat did (docs/dm-chat/protocol.md). Player
 * browsers never set it.
 */
export interface SourcePreviewHost {
  show(request: SourcePreviewRequest): void;
  /** `immediate`: Escape or a click; otherwise the host hides after a short delay (the pointer may move onto the popup). */
  hide(immediate: boolean): void;
}

let previewHost: SourcePreviewHost | null = null;

export function setSourcePreviewHost(host: SourcePreviewHost | null): void {
  previewHost = host;
}

/** JavaFX's WebView (the DM app) leaves `KeyboardEvent.key` empty, so keys are also recognised by their key code. */
export function isKey(event: KeyboardEvent, key: 'Enter' | 'Escape'): boolean {
  return event.key === key || !event.key && event.keyCode === (key === 'Enter' ? 13 : 27);
}

function hostedSourcePreview(row: HTMLElement, source: RollSource, host: SourcePreviewHost,
                             control: HTMLElement, detail?: string): HTMLElement {
  if (control === row) {
    row.tabIndex = 0;
    row.setAttribute('aria-label', `${row.textContent}. Source: ${source.name}`);
  }
  row.classList.add('has-source-preview', 'hosted-source-preview');
  const show = (focus: boolean) => {
    const bounds = row.getBoundingClientRect();
    host.show({ source: source.source, name: source.name, text: source.text, ...(detail ? { detail } : {}),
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
  return row;
}

export function sourcePreview(row: HTMLElement, source: RollSource | undefined,
                              control: HTMLElement = row, detail?: string): HTMLElement {
  if (!source) return row;
  if (previewHost) return hostedSourcePreview(row, source, previewHost, control, detail);
  const panel = el('div', { class: 'roll-source-preview', role: 'tooltip' },
    el('div', { class: 'shared-source' }, source.source),
    el('strong', {}, source.name), ...(detail ? [el('p', { class: 'source-preview-detail' }, detail)] : []), rich(source.text));
  if (control === row) {
    row.tabIndex = 0;
    row.setAttribute('aria-label', `${row.textContent}. Source: ${source.name}`);
  }
  panel.id = `roll-source-preview-${++previewId}`;
  control.setAttribute('aria-describedby', panel.id);
  row.classList.add('has-source-preview');
  const position = () => {
    row.classList.remove('source-preview-dismissed');
    const bounds = row.getBoundingClientRect();
    const margin = 12;
    const gap = 8;
    const sidebarLeft = row.closest('.sidebar')?.getBoundingClientRect().left ?? bounds.left;
    const availableLeft = sidebarLeft - gap - margin;
    if (availableLeft >= 160) {
      const width = Math.min(400, availableLeft);
      panel.style.width = `${width}px`;
      panel.style.maxHeight = `${Math.max(0, Math.min(380, window.innerHeight - 2 * margin))}px`;
      panel.style.left = `${sidebarLeft - gap - width}px`;
      const height = panel.getBoundingClientRect().height;
      panel.style.top = `${Math.max(margin, Math.min(bounds.top, window.innerHeight - margin - height))}px`;
    } else {
      const width = Math.max(0, Math.min(400, window.innerWidth - 2 * margin));
      const above = Math.max(0, bounds.top - gap - margin);
      const below = Math.max(0, window.innerHeight - margin - bounds.bottom - gap);
      const placeBelow = below >= above;
      panel.style.width = `${width}px`;
      panel.style.maxHeight = `${Math.min(380, placeBelow ? below : above)}px`;
      panel.style.left = `${Math.max(margin, Math.min(bounds.left, window.innerWidth - width - margin))}px`;
      const height = panel.getBoundingClientRect().height;
      panel.style.top = `${placeBelow ? bounds.bottom + gap : bounds.top - gap - height}px`;
    }
  };
  row.addEventListener('mouseenter', position);
  row.addEventListener(control === row ? 'focus' : 'focusin', position);
  row.addEventListener('keydown', event => {
    if (event.key === 'Escape') row.classList.add('source-preview-dismissed');
  });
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
  return real && typeof real === 'object' ? { ...m, expression: real.expression, rolls: real.rolls, total: real.total, secret: false } : null;
}

function isCriticalRoll(roll: RollMessage): boolean {
  const m = revealedSecret(roll) ?? roll;
  if (m.secret === true || (m.kind !== 'duality' && m.deathMove !== 'risk')) return false;
  const rolls = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  if (rolls.length < 2) return false;
  const result = dualityResult(rolls, m.total);
  const outcome = m.deathResult?.outcome ?? (result.outcome === 'crit' ? 'crit' : (m.outcome ?? result.outcome));
  return outcome === 'crit';
}

/** A roll card's title: the roll's label, else its kind (texts.json `roll.title.*`), marked as a reaction roll. */
function rollTitle(m: RollMessage, secret: boolean, duality: boolean): string {
  const title = m.label ?? sharedText(secret ? 'roll.title.secret' : duality ? 'roll.title.duality' : 'roll.title.dice');
  return m.source?.split(',').includes('reaction') ? sharedText('roll.title.reaction', { title }) : title;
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
      const tile = el('span', { class: `roll-die${discarded ? ' discarded' : ''}${duality ? (n === 0 ? ' hope' : ' fear') : ''}${secret ? ' secret' : ''}`, title: secret ? `${name}: secret` : `${detail.label}: ${value}${discarded ? ' (discarded)' : ''}` },
        el('span', { class: 'roll-die-name' }, name), el('strong', {}, shown));
      tile.setAttribute('aria-label', `${name}: ${secret ? 'secret' : value}${discarded ? ' (discarded)' : ''}`);
      dice.append(tile);
    }
  }
  const doubled = !secret && m.expression.startsWith('(') && m.expression.endsWith(')*2');
  const modifier = m.total / (doubled ? 2 : 1) - (duality ? values[0] + values[1] : values.reduce((n, v, i) => n + (kept[i] ? v : 0), 0));
  const equation = el('div', { class: 'roll-equation' }, dice,
    ...(secret ? [] : [el('span', { class: `roll-modifier${modifier < 0 ? ' negative' : ''}`, title: sharedText(duality ? 'chat.roll.combinedModifiersDice' : 'chat.roll.combinedModifiers') }, signed(modifier))]),
    ...(doubled ? [el('span', { class: 'roll-modifier', title: sharedText('chat.roll.doubledTitle') }, sharedText('chat.roll.doubledBadge'))] : []),
    el('span', { class: 'roll-equals' }, '='),
    el('div', { class: 'roll-total' }, el('span', {}, sharedText('chat.roll.total')), el('strong', {}, secret ? '?' : String(m.total))));
  const body = el('div', { class: 'roll-body' },
    sourcePreview(el('div', { class: 'roll-title' }, rollTitle(m, secret || !!revealed, duality)), m.rollSource), equation);
  if (revealed) body.append(el('p', { class: 'roll-secret-note' }, sharedText('chat.roll.secretNote')));
  if (secret) return body;
  if (duality) {
    const r = dualityResult(values, m.total);
    const outcome = m.deathResult?.outcome ?? (r.outcome === 'crit' ? 'crit' : (m.outcome ?? r.outcome));
    const badges = el('div', { class: 'roll-outcomes' }, el('span', { class: `roll-outcome ${outcome}` }, sharedText(`roll.outcome.${outcome}`)));
    if (typeof m.difficulty === 'number') {
      const success = dualitySucceeds(r, m.difficulty);
      badges.append(el('span', { class: `roll-outcome ${success ? 'success' : 'failure'}` },
        sharedText(success ? 'roll.difficulty.success' : 'roll.difficulty.failure', { difficulty: m.difficulty })));
    }
    body.append(badges);
    // Task TX3c: a converted roll names the conversion by its source's title (`undyingTexts`; stored rolls keep their old wording).
    if (m.deathResult) body.append(el('p', { class: 'muted' }, [
      sharedText('chat.roll.deathResult', { hope: m.deathResult.adjustedHope, bonus: signed(m.deathResult.bonus), budget: m.deathResult.budget }),
      ...m.deathResult.converted ? [undyingTexts(m).title] : [], ...m.deathResult.claimed ? [sharedText('chat.roll.recoveryResolved')] : [],
    ].join(sharedJoin('chat.roll.deathPartsJoin'))));
  }
  if (m.featureRoll) {
    body.append(el('div', { class: 'roll-feature-result' }, m.featureRoll.consequence));
  }
  const breakdown = el('details', { class: 'roll-breakdown' },
    el('summary', {}, sharedText('chat.roll.breakdown')),
    el('div', { class: 'roll-formula' }, m.expression),
    ...details.flatMap((d) => [
      sourcePreview(el('div', { class: 'roll-detail' },
        el('div', { class: 'roll-detail-source' }, el('span', {}, d.label),
          ...(d.rolls.length ? [el('small', {}, sharedText('chat.roll.dice', { expression: d.expression.replace(/^\+/, ''), faces: d.rolls.join(sharedJoin('chat.roll.facesJoin')) }))] : []),
          ...(d.notes ?? []).filter(note => d.label === note.label || d.label.startsWith(`${note.label}:`))
            .map(note => el('small', {}, note.impact))),
        el('strong', { class: d.total < 0 ? 'negative' : '' }, signed(d.total))), d.rollSource ?? (
          m.rollSource && (d.label === m.rollSource.name || d.label.startsWith(`${m.rollSource.name} damage`)) ? m.rollSource : undefined)),
      ...(d.notes ?? []).filter(note => d.label !== note.label && !d.label.startsWith(`${note.label}:`))
        .map((note) => el('div', { class: 'roll-detail roll-note' },
        el('span', {}, note.label), el('span', {}, note.impact))),
    ]),
    el('div', { class: 'roll-detail roll-detail-total' }, el('span', {}, sharedText('chat.roll.result')), el('strong', {}, String(m.total))));
  body.append(breakdown);
  return body;
}

const record = (value: unknown): Record<string, unknown> | undefined =>
  value !== null && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined;

/** One roll an automation batch committed with its action: label, dice faces and the client-trusted total. */
function automationRollRow(operation: Record<string, unknown>): HTMLElement | null {
  const roll = record(record(operation.roll)?.roll);
  if (!roll || typeof roll.total !== 'number' || !Number.isFinite(roll.total)) return null;
  const text = (value: unknown) => typeof value === 'string' && value.trim() ? value : undefined;
  const label = operation.type === 'chatRoll' || operation.type === 'roll' ? text(operation.label) ?? sharedText('chat.rolls.roll')
    : operation.type === 'damageRoll' ? text(operation.damageType) ? sharedText('chat.rolls.typedDamage', { type: text(operation.damageType) }) : sharedText('chat.rolls.damage')
    : operation.type === 'table' ? text(operation.text) ?? sharedText('chat.rolls.table')
    : operation.type === 'editDice' ? sharedText('chat.rolls.changedDice')
    : operation.type === 'requestRoll' ? sharedText('chat.rolls.requested') : undefined;
  if (!label) return null;
  const dice = (Array.isArray(roll.dice) ? roll.dice : []).flatMap(die => {
    const item = record(die);
    return item && typeof item.face === 'number' && typeof item.sides === 'number'
      ? [`d${item.sides}: ${item.face}${item.kept === false ? ' (dropped)' : ''}`] : [];
  });
  return el('div', { class: 'roll-detail' },
    el('div', { class: 'roll-detail-source' }, el('span', {}, label), ...(dice.length ? [el('small', {}, `[${dice.join(', ')}]`)] : [])),
    el('strong', {}, String(roll.total)));
}

/** The rolls an automation batch committed with an action report (`automationRolls`), as a roll breakdown. */
export function automationRollsView(operations: ChatMessage['automationRolls']): HTMLElement | null {
  const rows = (Array.isArray(operations) ? operations : []).flatMap(operation => {
    const row = record(operation) && automationRollRow(operation);
    return row ? [row] : [];
  });
  return rows.length ? el('details', { class: 'roll-breakdown automation-rolls' }, el('summary', {}, sharedText('chat.rolls.summary')), ...rows) : null;
}

export function renderLogEntry(e: LogEntry, playerId: string, onGrab?: (card: SharedCard, quantity: GrabQuantity) => Promise<void>,
                               onError?: (message: string) => void,
                               rollActions?: (m: RollMessage | ChatMessage) => HTMLElement | null): HTMLElement {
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
  const system = e.kind === 'chat' && !m.toId && m.fromId === 'dm' && (e.m.system === 'sceneEnd' || e.m.system === 'newSession') ? e.m.system : null;
  const emote = e.kind === 'chat' && e.m.emote === true;
  const helpAlly = e.kind === 'chat' && !m.toId ? e.m.helpAlly : null;
  const plainChat = e.kind === 'chat' && !m.toId && !e.m.sharedCard && !system && !emote && !helpAlly;
  const report = plainChat ? parseRestReport(e.m.text) : null;
  const damage = plainChat && !report ? parseDamageReport(e.m.text) : null;
  const action = plainChat && !report && !damage ? parseActionReport(e.m.text) : null;
  const reaction = e.kind === 'chat' && plainChat && !report && !damage && !action && e.m.reactionPrompt ? e.m.reactionPrompt : null;
  const card = el('article', { class: `entry${e.kind === 'roll' ? ' roll' : ''}${e.kind === 'roll' && isCriticalRoll(e.m) ? ' critical-roll' : ''}${report ? ' rest-report' : ''}${damage ? ' damage-report' : ''}${action ? ' action-report' : ''}${reaction ? ' reaction-report' : ''}${system ? ' system-report' : ''}${helpAlly ? ' help-ally-report' : ''}${m.toId ? ' whisper' : ''}${emote ? ' emote' : ''}` }, header);
  if (m.toId) {
    card.append(el('div', { class: 'message-recipient' }, el('span', { class: 'whisper-label' },
      sharedText('chat.whisperTo', { recipient: m.toId === 'dm' ? sharedText('chat.gmName') : m.to ?? (m.toId === playerId ? sharedText('chat.whisperYou') : m.toId) }))));
  }
  if (system && e.kind === 'chat') {
    const lines = e.m.text.split('\n');
    card.append(el('div', { class: 'system-banner' }, el('strong', {}, sharedText(system === 'newSession' ? 'chat.banner.newSession' : 'chat.banner.sceneEnded'))),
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
    el('ul', { class: 'rest-moves' }, ...report.lines.map((l) => el('li', {}, l))));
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
        // Task TX2c: a negated hit is styled by the same damage.negated text its report shows.
        el('span', { class: `damage-severity${damage.severity === sharedText('damage.negated') ? ' negated' : ''}` }, damage.severity))));
    if (damage.lines.length) card.append(el('ul', { class: 'damage-lines' }, ...damage.lines.map((l) => el('li', {}, l))));
    return card;
  }
  if (action) {
    card.append(el('div', { class: 'action-banner' }, el('strong', {}, e.kind === 'chat' && isDeathMoveReport(e.m, action.title) ? sharedText('chat.banner.deathMove') : sharedText('chat.banner.actionUsed'))),
      sourcePreview(el('div', { class: 'action-title' }, action.title), m.rollSource),
      el('ul', { class: 'action-lines' }, ...action.lines.map((l) => el('li', {}, l))));
    const rolls = e.kind === 'chat' ? automationRollsView(e.m.automationRolls) : null;
    if (rolls) card.append(rolls);
    if (e.kind === 'chat' && e.m.actionBenefits && rollActions) {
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
  card.append(e.kind === 'roll' ? rollContent(e.m) : e.m.sharedCard
    ? sourcePreview(renderSharedCard(e.m.sharedCard, onGrab, onError), m.rollSource)
    : sourcePreview(el('div', { class: 'message-text' }, e.m.text), m.rollSource));
  if (rollActions && (e.kind === 'roll' || e.m.actionBenefits || e.m.reactionPrompt)) {
    const actions = rollActions(e.m);
    if (actions) card.append(actions);
  }
  return card;
}
