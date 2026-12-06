// The Tag Team Roll setup dialog: the partner (two with Belt of Unity), the way to start it, its Hope cost and why it cannot
// start now. The host owns the rules (`/api/tag-team`); the dialog mirrors its cost and blockers so the player sees them first.
import { el, openDialog } from '../core/dom';
import { choiceField, type ChoiceControl, type ChoiceOption } from '../core/choice';
import type { Actor } from '../protocol';
import type { TagTeamOptions, TagTeamPartnerOption, TagTeamWayOption } from '../api';
import { sharedJoin, sharedPlural, sharedText } from './text-catalog';
import { characterChoice, characterOption, gameChoice, type CharacterIdentities } from './game-choice';

/** What the Tag Team dialog needs from the sheet's host. */
export interface TagTeamDialogHost {
  /** The host's Tag Team options for this character (`GET /api/tag-team/options`). */
  load(): Promise<TagTeamOptions>;
  /** Starts the Tag Team (`POST /api/tag-team` action `start`); throws the host's message when it did not start. */
  start(way: string, partners: string[]): Promise<void>;
  /** The other characters in play, which name the partners. */
  actors(): readonly Actor[];
  identities?: CharacterIdentities;
  /** Whether the character already takes part in a running Tag Team. */
  busy?(): boolean;
}

/** The Hope a way costs with these partners: the standard way with one partner costs that partner's `partnerHope`, if any. */
export function tagTeamCost(way: TagTeamWayOption, partners: readonly TagTeamPartnerOption[]): number {
  return way.id === 'standard' && partners.length === 1 ? partners[0].partnerHope ?? way.hope : way.hope;
}

/** The name a way shows: its source's name, the standard way's shared text otherwise. */
export const tagTeamWayName = (way: TagTeamWayOption): string => way.name ?? sharedText('tagTeam.way.standard');

/**
 * Why `way` cannot start a Tag Team with `partners` now (the host checks the same), or undefined. `name` names a partner and
 * `busy` tells whether the initiator already takes part in a running Tag Team. The partner count is checked by
 * {@link tagTeamStartBlocker}.
 */
export function tagTeamWayBlocker(options: TagTeamOptions, way: TagTeamWayOption, partners: readonly TagTeamPartnerOption[],
  name: (actorId: string) => string, busy = false): string | undefined {
  if (busy) return sharedText('tagTeam.blocked.busy');
  if (way.sessionLimit && options.used >= options.max) return sharedText('tagTeam.blocked.noUses', { used: options.used, max: options.max });
  if (way.usesLeft === 0) return sharedText('tagTeam.blocked.wayUsed', { way: tagTeamWayName(way) });
  const unpaired = way.pair !== undefined ? partners.find(partner => !partner.pairs.includes(way.pair!)) : undefined;
  if (unpaired) return sharedText('tagTeam.blocked.pair', { name: name(unpaired.actorId), way: tagTeamWayName(way) });
  const occupied = partners.find(partner => partner.busy);
  if (occupied) return sharedText('tagTeam.blocked.partnerBusy', { name: name(occupied.actorId) });
  const cost = tagTeamCost(way, partners);
  if (options.hope < cost) return sharedText('tagTeam.blocked.hope', { cost, hope: options.hope });
  return undefined;
}

/** Why the Start button cannot start this Tag Team: the way's blocker, or a partner count that does not fit the way. */
export function tagTeamStartBlocker(options: TagTeamOptions, way: TagTeamWayOption | undefined, partners: readonly TagTeamPartnerOption[],
  name: (actorId: string) => string, busy = false): string | undefined {
  if (!way) return sharedText('tagTeam.blocked.chooseWay');
  return tagTeamWayBlocker(options, way, partners, name, busy)
    ?? (partners.length !== way.partners ? sharedPlural('tagTeam.blocked.choosePartners', way.partners, { count: way.partners }) : undefined);
}

/** The stat line of a way's card: its cost with these partners, whether it uses the session's Tag Team, its partners and uses left. */
function wayMeta(way: TagTeamWayOption, partners: readonly TagTeamPartnerOption[]): string {
  const cost = tagTeamCost(way, partners);
  return [cost ? sharedText('tagTeam.way.cost', { hope: cost }) : sharedText('tagTeam.way.free'),
    sharedText(way.sessionLimit ? 'tagTeam.way.sessionUse' : 'tagTeam.way.noSessionUse'),
    ...way.partners > 1 ? [sharedPlural('tagTeam.way.partners', way.partners, { count: way.partners })] : [],
    ...way.usesLeft !== undefined ? [sharedPlural('tagTeam.way.usesLeft', way.usesLeft, { count: way.usesLeft })] : [],
  ].join(sharedJoin('tagTeam.way.metaJoin'));
}

/** Opens the Tag Team dialog of the character the sheet `host` element belongs to; it loads the host's options first. */
export function openTagTeam(host: HTMLElement, deps: TagTeamDialogHost): void {
  const content = el('div', { class: 'tag-team-setup' }, el('p', { class: 'muted' }, sharedText('tagTeam.dialog.loading')));
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary', disabled: true }, sharedText('tagTeam.dialog.go'));
  cancel.addEventListener('click', () => dialog.close());
  const dialog = openDialog({ class: 'dh dh-rolldlg tag-team-dialog', ariaLabel: sharedText('tagTeam.dialog.title'), owner: host.ownerDocument,
    heading: 'h4', title: sharedText('tagTeam.dialog.title'), body: [content, error], actions: [cancel, go], cancel, primary: go });
  deps.load().then(options => setupTagTeam(options, deps, { content, error, cancel, go, close: () => dialog.close() }), (e: Error) => {
    content.replaceChildren();
    error.textContent = e.message;
  });
}

/** The parts of the open Tag Team dialog that its loaded options fill. */
interface TagTeamDialogParts { content: HTMLElement; error: HTMLElement; cancel: HTMLButtonElement; go: HTMLButtonElement; close(): void }

/** Fills the Tag Team dialog with the partner and way pickers, the cost and the guidance for the host's `options`. */
function setupTagTeam(options: TagTeamOptions, deps: TagTeamDialogHost, { content, error, cancel, go, close }: TagTeamDialogParts): void {
  const actors = new Map(deps.actors().map(actor => [actor.id, actor]));
  const partners = options.partners.filter(partner => actors.has(partner.actorId));
  const name = (actorId: string) => actors.get(actorId)?.name ?? actorId;
  const chosenPartners = () => partners.filter(partner => partnerPicker.values.includes(partner.actorId));
  const selectedWay = () => options.ways.find(way => way.id === wayPicker.value);
  const wayOptions = (): ChoiceOption[] => options.ways.map(way => {
    const blocker = tagTeamWayBlocker(options, way, chosenPartners(), name, deps.busy?.());
    return { id: way.id, label: tagTeamWayName(way), meta: wayMeta(way, chosenPartners()), ...blocker && { disabled: blocker } };
  });
  const partnerOptions = (): ChoiceOption[] => partners.map(partner => ({
    ...characterOption(actors.get(partner.actorId)!, deps.identities?.(partner.actorId),
      partner.busy ? sharedText('tagTeam.blocked.partnerBusy', { name: name(partner.actorId) }) : undefined),
    ...partner.partnerHope !== undefined && { marker: sharedText('tagTeam.dialog.partnerHope', { hope: partner.partnerHope }) },
  }));
  const makePartnerPicker = (max: number, value: readonly string[]): ChoiceControl => characterChoice({
    label: sharedText('tagTeam.dialog.partnerAria'), max, options: partnerOptions(), onChange: () => refresh(),
    value: value.length ? value.slice(0, max) : partners.filter(partner => !partner.busy).slice(0, max).map(partner => partner.actorId) });
  let partnerMax = options.ways[0]?.partners ?? 1;
  let partnerPicker = makePartnerPicker(partnerMax, []);
  // A way for more partners (Belt of Unity) lets the picker hold that many: the picker is rebuilt with the chosen partners kept.
  const fitPartners = () => {
    const max = selectedWay()?.partners ?? 1;
    if (max === partnerMax) return;
    partnerMax = max;
    partnerPicker = makePartnerPicker(max, partnerPicker.values);
    partnerBox.replaceChildren(choiceField(partnerCaption(max), partnerPicker));
  };
  const wayPicker = gameChoice({ label: sharedText('tagTeam.dialog.wayAria'), presentation: 'cards', options: [],
    onChange: () => { fitPartners(); refresh(); } });
  const partnerCaption = (max: number) => sharedText(max > 1 ? 'tagTeam.dialog.partnersLabel' : 'tagTeam.dialog.partnerLabel');
  const partnerBox = el('div', { class: 'tag-team-partners' }, choiceField(partnerCaption(partnerMax), partnerPicker));
  const cost = el('span', {});
  const usage = el('span', { class: 'muted' }, sharedText('tagTeam.dialog.usage', { used: options.used, max: options.max }));
  const guidance = el('p', { class: 'muted' });
  // The first way that can start now is chosen, else the first one, whose blocker the error line shows.
  const initial = wayOptions();
  wayPicker.setOptions(initial, [(initial.find(option => !option.disabled) ?? initial[0])?.id ?? ''].filter(Boolean));
  fitPartners();
  const refresh = () => {
    wayPicker.setOptions(wayOptions());
    const way = selectedWay();
    const chosen = chosenPartners();
    const price = way ? tagTeamCost(way, chosen) : 0;
    cost.textContent = sharedText(price ? 'tagTeam.dialog.cost' : 'tagTeam.dialog.costFree', { cost: price, hope: options.hope });
    guidance.textContent = chosen.length
      ? sharedText('tagTeam.dialog.guidance', { partners: chosen.map(partner => name(partner.actorId)).join(sharedJoin('tagTeam.dialog.partnersJoin')),
        fear: chosen.length + 1 })
      : sharedText('tagTeam.dialog.guidanceNoPartner');
    const blocker = partners.length ? tagTeamStartBlocker(options, way, chosen, name, deps.busy?.()) : sharedText('tagTeam.blocked.noPartners');
    error.textContent = blocker ?? '';
    go.disabled = pending || !!blocker;
  };
  let pending = false;
  go.addEventListener('click', async () => {
    const way = selectedWay();
    if (pending || !way || tagTeamStartBlocker(options, way, chosenPartners(), name, deps.busy?.())) return;
    pending = true;
    go.disabled = cancel.disabled = wayPicker.disabled = partnerPicker.disabled = true;
    try {
      await deps.start(way.id, chosenPartners().map(partner => partner.actorId));
      close();
    } catch (e) {
      pending = false;
      cancel.disabled = wayPicker.disabled = partnerPicker.disabled = false;
      refresh();
      error.textContent = (e as Error).message;
    }
  });
  content.replaceChildren(partnerBox, choiceField(sharedText('tagTeam.dialog.wayLabel'), wayPicker),
    el('div', { class: 'tag-team-cost' }, cost, usage), guidance);
  refresh();
  partnerPicker.focus();
}
