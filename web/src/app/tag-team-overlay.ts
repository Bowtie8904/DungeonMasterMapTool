// The Tag Team Roll panel on the map: every running Tag Team Roll (map state `tagTeams`) at the top centre, between the tool
// rail and the countdowns. Everyone sees it; only the players of the participants get its buttons (cancel, pick, Gain Hope,
// damage, No damage and finish), which go to the host (`POST /api/tag-team`). The host links the rolls and damage rolls; the
// panel's damage buttons run what the damaging roll's chat card runs (its weapon damage and its after-roll damage actions).
import { tagTeamAction, type TagTeamRequest } from '../api';
import { el, setDisabledReason } from '../core/dom';
import type { Actor, GameState, RollMessage, TagTeam, TagTeamParticipant } from '../protocol';
import { damageTypeChoice } from '../daggerheart/game-choice';
import { isWeaponAttack, rollWeaponDamage, type RollButtonSheet } from '../daggerheart/rollbuttons';
import { damageTypeTag, tagTeamBadges, tagTeamNames } from '../daggerheart/tag-team-card';
import { tagTeamChosen, tagTeamDamageReady, tagTeamDamageTotal, tagTeamDamageType, tagTeamDamaging, tagTeamHasRoll,
  tagTeamNeedsDamage, tagTeamPicking, tagTeamTypesDiffer } from '../daggerheart/tag-team-state';
import { sharedJoin, sharedText } from '../daggerheart/text-catalog';

/** What the Tag Team Roll panel needs from the App shell. */
export interface TagTeamOverlayHost {
  readonly store: { readonly state: GameState | null };
  /** This login's player ID; the panel's buttons are for the participants this player owns. */
  playerId(): string;
  toast(text: string): void;
  /** A posted roll in the chat log, by ID and timestamp. */
  roll(id: number, ts: number): RollMessage | undefined;
  /** The sheet of one of the player's own characters, loaded if needed (its damage actions roll the damage). */
  sheet(actorId: string): Promise<RollButtonSheet | undefined>;
  /** Saves the pending edits of the player's own character before the host changes its sheet. */
  flush(actorId: string): Promise<void>;
}

/** The Tag Team Roll panel; `send` is the host request (the real one unless a test replaces it). */
export class TagTeamOverlay {
  readonly element = el('aside', { class: 'tag-team-overlay hidden', role: 'region' });
  /** The teams the player collapsed to their heading line (view state only). */
  private readonly collapsed = new Set<string>();
  private pending = false;

  constructor(private readonly host: TagTeamOverlayHost, private readonly send: (body: TagTeamRequest) => Promise<void> = tagTeamAction) {}

  render(): void {
    const teams = this.host.store.state?.tagTeams ?? [];
    for (const id of [...this.collapsed]) if (!teams.some(team => team.id === id)) this.collapsed.delete(id);
    this.element.classList.toggle('hidden', teams.length === 0);
    this.element.setAttribute('aria-label', sharedText('tagTeam.panel.aria'));
    this.element.replaceChildren(...teams.map(team => this.team(team)));
  }

  private actor(actorId: string): Actor | undefined {
    return this.host.store.state?.actors.find(actor => actor.id === actorId);
  }

  /** The participants of `team` this player owns. */
  private own(team: TagTeam): TagTeamParticipant[] {
    return team.participants.filter(p => !!this.host.playerId() && this.actor(p.actorId)?.ownerId === this.host.playerId());
  }

  private team(team: TagTeam): HTMLElement {
    const collapsed = this.collapsed.has(team.id);
    const toggle = el('button', { type: 'button', class: 'tag-team-collapse', ariaLabel: collapsed ? 'Expand' : 'Collapse',
      ariaExpanded: String(!collapsed) }, collapsed ? '+' : '–');
    toggle.addEventListener('click', () => {
      if (collapsed) this.collapsed.delete(team.id);
      else this.collapsed.add(team.id);
      this.render();
    });
    const head = el('div', { class: 'tag-team-head' }, el('span', {}, sharedText('tagTeam.panel.title', { names: tagTeamNames(team) })), toggle);
    const panel = el('section', { class: 'tag-team-panel', ariaLabel: sharedText('tagTeam.panel.title', { names: tagTeamNames(team) }) }, head);
    if (collapsed) return panel;
    const own = this.own(team);
    if (!team.chosen) panel.append(...team.participants.map(p => this.slot(p)), ...this.beforePick(team, own));
    else panel.append(...this.afterPick(team, own));
    return panel;
  }

  private portrait(actorId: string, name: string, small = false): HTMLElement {
    const actor = this.actor(actorId);
    const node = el('span', { class: `tag-team-portrait${small ? ' small' : ''}`, ariaHidden: 'true' },
      actor?.artwork ? el('img', { src: actor.artwork, alt: '' }) : name.trim().slice(0, 1).toUpperCase());
    if (!actor?.artwork && actor?.ownerColor) node.style.backgroundColor = actor.ownerColor;
    return node;
  }

  /** A participant's slot before the pick: its roll's label, badges and total, or that it has not rolled yet. */
  private slot(p: TagTeamParticipant): HTMLElement {
    const roll = p.roll;
    return el('div', { class: `tag-team-slot${roll ? '' : ' waiting'}` }, this.portrait(p.actorId, p.name),
      el('div', { class: 'tag-team-mid' }, el('b', {}, roll ? sharedText('tagTeam.panel.slotRoll', { name: p.name, label: roll.label }) : p.name),
        roll ? tagTeamBadges(roll.outcome, roll.success) : el('span', { class: 'muted' }, sharedText('tagTeam.panel.waiting'))),
      el('strong', { class: 'tag-team-total' }, roll ? String(roll.total) : '—'));
  }

  /** The buttons while the participants roll and pick: Cancel (no roll yet), Use <name>'s roll, End. */
  private beforePick(team: TagTeam, own: TagTeamParticipant[]): HTMLElement[] {
    const picking = tagTeamPicking(team);
    if (!own.length) return picking ? [el('div', { class: 'muted tag-team-hint' }, sharedText('tagTeam.panel.picking', { names: tagTeamNames(team) }))] : [];
    const actorId = own[0].actorId;
    const buttons: HTMLButtonElement[] = [];
    if (!tagTeamHasRoll(team)) buttons.push(this.button(team.hopeSpent ? sharedText('tagTeam.panel.cancel', { hope: team.hopeSpent }) : sharedText('tagTeam.panel.cancelFree'),
      { actorId, action: 'cancel', teamId: team.id }, own.map(p => p.actorId)));
    if (picking) for (const p of team.participants)
      buttons.push(this.button(sharedText('tagTeam.panel.use', { name: p.name }), { actorId, action: 'pick', teamId: team.id, pick: p.actorId }, [], true));
    if (tagTeamHasRoll(team)) buttons.push(this.button(sharedText('tagTeam.panel.end'), { actorId, action: 'end', teamId: team.id }, []));
    return [el('div', { class: 'tag-team-actions' }, ...buttons)];
  }

  /** The result of the picked roll, Gain Hope, the damage of the damaging rolls and the button that finishes the Tag Team Roll. */
  private afterPick(team: TagTeam, own: TagTeamParticipant[]): HTMLElement[] {
    const chosen = tagTeamChosen(team);
    const outcome = team.outcome ?? chosen?.roll?.outcome ?? 'hope';
    const by = team.participants.find(p => p.actorId === team.chosenBy)?.name ?? this.actor(team.chosenBy ?? '')?.name ?? '';
    const parts: HTMLElement[] = [el('div', { class: `tag-team-result ${outcome}` }, el('strong', { class: 'tag-team-total' }, String(chosen?.roll?.total ?? '—')),
      el('div', {}, tagTeamBadges(outcome, team.success),
        el('div', { class: 'muted' }, [sharedText('tagTeam.panel.chosen', { name: chosen?.name ?? '', by }),
          ...team.fearAdded ? [sharedText('tagTeam.panel.fearAdded', { count: team.fearAdded })] : []].join(sharedJoin('tagTeam.panel.factsJoin')))))];
    const withHope = outcome === 'hope' || outcome === 'crit';
    const claimed = team.participants.filter(p => p.hopeClaimed);
    if (withHope && claimed.length) parts.push(el('div', { class: 'muted tag-team-hint' },
      sharedText('tagTeam.panel.hopeClaimed', { names: claimed.map(p => p.name).join(sharedJoin('tagTeam.panel.namesJoin')) })));
    const hope = withHope ? own.filter(p => !p.hopeClaimed).map(p => this.button(
      sharedText(outcome === 'crit' ? 'tagTeam.panel.gainHopeCrit' : 'tagTeam.panel.gainHope', { name: p.name }),
      { actorId: p.actorId, action: 'hope', teamId: team.id }, [p.actorId], true)) : [];
    if (hope.length) parts.push(el('div', { class: 'tag-team-actions' }, ...hope));
    const needsDamage = tagTeamNeedsDamage(team);
    if (needsDamage) parts.push(...this.damage(team, own));
    if (!own.length) return parts;
    const actorId = own[0].actorId;
    const finishers = own.map(p => p.actorId);
    const total = tagTeamDamageTotal(team);
    const type = tagTeamDamageType(team);
    // Every damaging participant chose No damage: nothing is dealt, the Tag Team Roll is done.
    const finish = !needsDamage || tagTeamDamageReady(team) && !team.participants.some(p => p.damage)
      ? this.button(sharedText('tagTeam.panel.done'), { actorId, action: 'finish', teamId: team.id }, finishers, true)
      : tagTeamDamageReady(team) ? this.button(sharedText('tagTeam.panel.deal', { total, type: sharedText(`tagTeam.card.typeName.${type}`) }),
        { actorId, action: 'finish', teamId: team.id }, finishers, true)
      : this.button(sharedText('tagTeam.panel.end'), { actorId, action: 'end', teamId: team.id }, []);
    parts.push(el('div', { class: 'tag-team-actions' }, finish));
    return parts;
  }

  /** The damaging rolls' damage rows, the combined total and, when the types differ, the damage type choice. */
  private damage(team: TagTeam, own: TagTeamParticipant[]): HTMLElement[] {
    const damaging = tagTeamDamaging(team);
    const rows = damaging.flatMap(p => {
      const row = el('div', { class: 'tag-team-damage-row' }, this.portrait(p.actorId, p.name, true), el('span', {}, p.roll?.label ?? p.name));
      if (p.damage) row.append(damageTypeTag(p.damage.type), el('strong', {}, String(p.damage.total)));
      else if (p.damageSkipped) row.append(el('span', { class: 'muted' }, sharedText('tagTeam.panel.damageSkipped')));
      else if (!own.includes(p)) row.append(el('span', { class: 'muted' }, sharedText('tagTeam.panel.damageWaitingFor', { name: p.name })));
      else return [row, this.damageActions(team, p)];
      return [row];
    });
    if (damaging.filter(p => p.damage).length > 1) rows.push(el('div', { class: 'tag-team-damage-row total' }, el('span', {}),
      el('span', {}, sharedText('tagTeam.panel.combined')), el('strong', {}, String(tagTeamDamageTotal(team)))));
    const parts = [el('div', { class: 'tag-team-section' }, sharedText('tagTeam.panel.damage')), el('div', { class: 'tag-team-damage' }, ...rows)];
    if (tagTeamTypesDiffer(team)) {
      const type = tagTeamDamageType(team);
      if (own.length) {
        const choice = damageTypeChoice(sharedText('tagTeam.panel.damageType'), type, value => {
          if (value !== type) void this.run({ actorId: own[0].actorId, action: 'damageType', teamId: team.id, damageType: value }, []);
        });
        choice.disabled = this.pending;
        parts.push(el('div', { class: 'tag-team-type-row' }, el('span', { class: 'muted' }, sharedText('tagTeam.panel.damageType')), choice.element));
      } else parts.push(el('div', { class: 'muted tag-team-hint' }, sharedText('tagTeam.panel.damageTypeIs', { type: sharedText(`tagTeam.card.typeName.${type}`) })));
    }
    return parts;
  }

  /**
   * The damage buttons of the player's own damaging roll before its damage is in: the weapon damage of an attack and each
   * after-roll action of the roll whose rule rolls damage (a click runs the roll card's own button), then No damage. They come
   * from the roll's chat card and the character's sheet, so they are filled in once the sheet answers.
   */
  private damageActions(team: TagTeam, p: TagTeamParticipant): HTMLElement {
    const skip = this.button(sharedText('tagTeam.panel.noDamage'), { actorId: p.actorId, action: 'skipDamage', teamId: team.id }, []);
    const box = el('div', { class: 'tag-team-actions tag-team-damage-actions' }, skip);
    const hint = () => el('span', { class: 'muted tag-team-hint' }, sharedText('tagTeam.panel.rollDamageHint'));
    const m = p.roll && this.host.roll(p.roll.id, p.roll.ts);
    if (!m) {
      box.prepend(hint());
      return box;
    }
    void this.loadDamageActions(m, p.actorId).then(buttons => box.prepend(...buttons.length ? buttons : [hint()]),
      (e: Error) => { box.prepend(hint()); this.host.toast(e.message); });
    return box;
  }

  /** The damage buttons of a damaging roll `m` of the player's character `actorId` (see {@link damageActions}). */
  private async loadDamageActions(m: RollMessage, actorId: string): Promise<HTMLButtonElement[]> {
    const sheet = await this.host.sheet(actorId);
    if (!sheet) return [];
    const buttons: HTMLButtonElement[] = [];
    if (isWeaponAttack(m)) {
      const weapon = el('button', { type: 'button', class: 'small primary', disabled: this.pending,
        title: sharedText('rollButtons.damageTitle', { weapon: m.weapon! }) }, sharedText('tagTeam.panel.rollDamage'));
      weapon.addEventListener('click', () => rollWeaponDamage(m, sheet, this.host));
      buttons.push(weapon);
    }
    for (const action of await sheet.bus.rollActions?.(m, this.host.playerId()) ?? []) {
      const source = action.damage;
      if (!source) continue;
      const button = el('button', { type: 'button', class: 'small primary', disabled: this.pending || source.disabled }, source.textContent ?? '');
      if (source.disabled && source.title) setDisabledReason(button, source.title);
      button.addEventListener('click', () => source.click());
      buttons.push(button);
    }
    return buttons;
  }

  /** A participant's button; `flush` names the player's characters whose sheets the host changes with this request. */
  private button(label: string, request: TagTeamRequest, flush: string[], primary = false): HTMLButtonElement {
    const button = el('button', { type: 'button', class: `small${primary ? ' primary' : ''}`, disabled: this.pending }, label);
    button.addEventListener('click', () => { void this.run(request, flush); });
    return button;
  }

  private async run(request: TagTeamRequest, flush: string[]): Promise<void> {
    if (this.pending) return;
    this.pending = true;
    this.element.querySelectorAll('button').forEach(button => { button.disabled = true; });
    try {
      for (const actorId of flush) await this.host.flush(actorId);
      await this.send(request);
    } catch (e) {
      this.host.toast((e as Error).message);
    } finally {
      this.pending = false;
      this.render();
    }
  }
}
