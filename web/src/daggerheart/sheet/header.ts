// The sheet header: portrait, name and identity, rest, death-move and Help an Ally buttons, level and tier, Hope,
// Proficiency and the header resources of v2 sources; and the banners shown instead of the pages before the sheet is ready.
import { el } from '../../core/dom';
import { editTokenArtwork } from '../../token-artwork';
import { multiclassesOf, tierOf } from '../data';
import { activeFeatures } from '../engine';
import { openDemiplaneImport } from '../demiplane-view';
import { openLevelUp, openMancer, openTransformation } from '../mancer';
import { MAX_LEVEL, shortSubclass } from '../rules';
import { openTestingEditor } from '../testing-view';
import { openRestDialog } from '../rest-view';
import { reportedRestDice } from '../rest';
import { canMakeDeathMove } from '../death';
import { openScarsDialog } from '../death-view';
import { sheetContext, sheetSources } from '../../automation-v2/dispatch';
import { effectCounterViews, headerResources, resourceViews } from '../../automation-v2/surfaces';
import { inlineMessage, resourceField, resourceGroupField } from '../../automation-v2/widgets';
import { v2AdjustResource, v2RunAction } from './sheet-actions';
import { isAnyKey } from '../../keys';
import { displayedPronouns, pronounsText, type SheetCtx } from './context';
import { card, levelBox, tag, vital } from './widgets';
import { textEdit } from './edit-controls';
import { v2DicePoolBoxes } from './dice-pools';
import { hopePips, proficiencyPips, vitals } from './vitals';

export function ancestryBanner(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const choose = el('button', { class: 'primary', type: 'button' }, 'Choose retained ancestry feature');
  choose.addEventListener('click', () => {
    if (c.testingCharacter) void openTestingEditor(ctx.root, c, () => ctx.render());
    else void openTransformation(ctx.root, c, () => ctx.render());
  });
  return card('Only Skin Deep', null, 'Choose the single ancestry feature your Shapeshifter retains before using the sheet.', choose);
}

export function startBanner(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const go = el('button', { class: 'primary', type: 'button' }, 'Create Character');
  go.addEventListener('click', () => { void openMancer(ctx.root, c, () => ctx.render()); });
  const importButton = el('button', { type: 'button', disabled: !opts.actorId || !opts.onImport || opts.readOnly?.() === true }, 'Import from Demiplane');
  importButton.addEventListener('click', () => {
    if (!opts.actorId || !opts.onImport || opts.readOnly?.()) return;
    openDemiplaneImport(opts.actorId, () => !opts.readOnly?.() && c.mancer?.done === false && !c.className, async (imported, portrait) => {
      try { return await opts.onImport!(imported, portrait); }
      finally { ctx.render(false); }
    });
  });
  return el(
    'div', { class: 'dh-start' },
    el('h2', {}, 'Create your character'),
    el('p', {}, 'This sheet is empty. The Character Mancer guides you step by step through class, heritage, traits, gear and more - it only takes a few minutes.'),
    el('div', { class: 'acts' }, go, el('span', { class: 'muted' }, 'or'), importButton),
  );
}

export function header(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const { portrait, portraitError } = portraitBlock(ctx);
  const scars = el('button', { class: 'small', type: 'button' }, `Scars (${c.scars ?? 0})`);
  scars.addEventListener('click', () => openScarsDialog(ctx.root, c, ctx.render));
  return el(
    'header', { class: 'ident' },
    el(
      'div', { class: 'ident-profile' },
      el(
        'div', { class: 'profile-top' },
        el('div', { class: 'portrait-wrap' }, portrait, portraitError),
        el('div', { class: 'ident-main' }, ...identity(ctx), ...headerActions(ctx),
          ...(c.pendingDeathRoll ? [el('p', { class: 'muted' }, 'Risk recovery pending — resolve the result in chat before rolling.')] : []),
          ...(c.deathNarrative ? [el('p', { class: 'muted' }, c.deathNarrative)] : [])),
      ),
      ...(c.mancer?.done === false ? [] : [el('div', { class: 'header-vitals-row' }, vitals(ctx))]),
    ),
    el(
      'div', { class: 'ident-right' },
      el(
        'div', { class: 'lvl-row' },
        levelBox(c.level, 'Level'), levelBox(tierOf(c.level), 'Tier'),
        levelUpButton(ctx),
      ),
      vital('Hope', el('div', {}, hopePips(ctx), scars)),
      vital('Proficiency', proficiencyPips(ctx)),
      v2HeaderResources(ctx),
      // A v2 source's dice pools (presentation.dicePools), in the same vital box.
      ...activeFeatures(c).flatMap(f => v2DicePoolBoxes(ctx, f.automation).map(pool => vital(pool.label, pool.box))),
    ),
  );
}

/** The portrait, which opens the character image editor in edit mode, and the message of a failed change. */
function portraitBlock(ctx: SheetCtx): { portrait: HTMLElement; portraitError: HTMLElement } {
  const { c, opts } = ctx;
  const portrait = el('div', { class: 'portrait', title: ctx.canEdit() ? 'Edit character image' : 'Character image' });
  const artwork = opts.bus?.artwork ?? opts.artwork;
  if (artwork) portrait.append(el('img', { src: artwork, alt: '' }));
  else portrait.textContent = c.name.slice(0, 1).toUpperCase();
  const portraitError = el('span', { class: 'error portrait-error', role: 'alert' }, ctx.state.portraitError);
  if (!ctx.canEdit() || !opts.actorId) return { portrait, portraitError };
  portrait.classList.add('editable-portrait');
  portrait.tabIndex = 0;
  portrait.setAttribute('role', 'button');
  portrait.setAttribute('aria-label', 'Edit character image');
  portrait.append(el('span', { class: 'portrait-edit-indicator' }, 'Edit image'));
  let editing = false;
  const edit = async () => {
    if (editing || !ctx.canEdit()) return;
    editing = true;
    ctx.state.portraitError = '';
    try {
      const artwork = await editTokenArtwork(opts.actorId!, ctx.canEdit);
      if (artwork) {
        opts.artwork = artwork;
        if (opts.bus) opts.bus.artwork = artwork;
        ctx.render(false);
      }
    } catch (error) {
      ctx.state.portraitError = `Could not update character image: ${(error as Error).message}`;
      ctx.render(false);
    }
    finally { editing = false; }
  };
  portrait.addEventListener('click', () => { void edit(); });
  portrait.addEventListener('keydown', event => {
    if ((isAnyKey(event, 'Enter', ' ')) && ctx.canEdit()) { event.preventDefault(); void edit(); }
  });
  return { portrait, portraitError };
}

/** The name (editable in edit mode) with the pronouns, and the class, multiclass, domain, heritage and player lines. */
function identity(ctx: SheetCtx): HTMLElement[] {
  const { c, opts } = ctx;
  const sub = (label: string, ...bold: string[]) => el('div', { class: 'sub' }, label, ...bold.map((b) => el('b', {}, b)));
  const classText = (className?: string, subclass?: string) => [className?.trim(), subclass?.trim()].filter(Boolean).join(' - ');
  const primaryClass = classText(c.className, c.subclass);
  const ancestry = (c.ancestry ?? '').split(' / ').map(name => name.trim()).filter(Boolean).join('-');
  const transformation = c.transformation?.trim();
  const heritage = [c.community?.trim(), transformation, ancestry].filter(Boolean).join(' ');
  return [
    el('p', { class: 'name' }, ctx.canEdit() ? textEdit(ctx, 'Character name', c.name, value => {
      c.name = value;
      if ('Name' in c.description) c.description.Name = value;
    }, true) : c.name, ctx.state.pronounsDisplay = el('span', { class: 'muted', style: 'font-size:13px;font-weight:400' }, pronounsText(displayedPronouns(c))),
      ...(opts.readOnly?.() ? [el('span', { class: 'tag', style: 'margin-left:8px', role: 'status' }, 'Disabled - read-only')] : [])),
    ...(c.testingCharacter ? [tag('TESTING CHARACTER - unrestricted', 'hope')] : []),
    ...(primaryClass ? [sub('Class: ', primaryClass)] : []),
    ...multiclassesOf(c).flatMap((m) => {
      const domain = m.domain?.trim();
      const details = [classText(m.className, shortSubclass(m.subclass ?? '')), domain ? `Domain: ${domain}` : ''].filter(Boolean).join(' - ');
      return details ? [sub('Multiclass: ', details)] : [];
    }),
    sub('Domains: ', c.domains.join(' & ')),
    ...(heritage ? [sub('Heritage: ', heritage)] : []),
    ...(c.player ? [sub('Played by ', c.player)] : []),
  ];
}

/** The rest and death-move buttons, and Help an Ally. */
function headerActions(ctx: SheetCtx): HTMLElement[] {
  const { c, opts } = ctx;
  const death = el('button', { class: 'small', type: 'button', title: 'Choose a death move when all HP are marked' }, 'Death move...');
  death.disabled = !canMakeDeathMove(c);
  death.addEventListener('click', () => ctx.dialogs.death());
  const restActions = el(
    'div', { class: 'header-actions' },
    ...([['Short rest', 'short', 'Short rest: refreshes short-rest abilities and ends effects lasting until a rest'], ['Long rest', 'long', 'Long rest: refreshes all rest abilities and ends effects lasting until a rest']] as const)
      .map(([label, kind, title]) => {
        const b = el('button', { class: 'small', type: 'button', title }, label);
        b.addEventListener('click', () => openRestDialog(ctx.root, c, kind, (summary, result) => { opts.onLog?.(summary, undefined, kind === 'short' ? reportedRestDice(result) : undefined); opts.onChange?.(); ctx.render(); },
          opts.onRest, {
            // The other characters' host-linked copies, and the action a rest choice casts before the rest (restConfig cast).
            ...opts.v2Actors && { actors: opts.v2Actors },
            ...opts.onV2Commit && { cast: async (sourceKey: string, ruleId: string) => {
              const source = sheetSources(c).sources.find(item => item.key === sourceKey);
              const name = source?.name ?? 'The spell';
              const message = await v2RunAction(c, ctx.v2, { sourceKey, ruleId, changed: name, rowLabel: name });
              if (message) throw new Error(message);
            } },
          }));
        return b;
      }),
    death,
  );
  const help = el('button', { class: 'small', type: 'button', disabled: !opts.onHelpAlly,
    title: 'Spend 1 Hope to help an ally make an action roll' }, 'Help an Ally');
  help.addEventListener('click', () => { void ctx.dialogs.help().catch((e: Error) => opts.onLog?.(`Could not open Help an Ally: ${e.message}`)); });
  return [restActions, el('div', { class: 'header-actions' }, help)];
}

/**
 * The header resources and counters of the sheet's v2 sources, filled once they are evaluated: single resources, resource
 * groups (a circular widget in one vital box) and effect counters of features.
 */
function v2HeaderResources(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const host = el('div', { class: 'v2-header-resources', style: 'display:contents' });
  const errorMessage = inlineMessage('');
  errorMessage.hidden = true;
  const sources = sheetSources(c).sources;
  const featureAutomations = new Set<unknown>([...activeFeatures(c), ...c.heritage].map(f => f.automation));
  void Promise.all(sources.map(async source => {
    const runtime = { ...sheetContext(c, { sources, fear: { value: opts.gmFear?.() ?? 0, max: 12 } }), ...opts.actorId && { ownActor: opts.actorId } };
    return { source, resources: await resourceViews(runtime, source),
      counters: featureAutomations.has(source.automation) ? await effectCounterViews(runtime, source) : [] };
  })).then(rows => {
    // A card's or item's resources show on that card; class and other resources show here.
    const resources = headerResources(rows);
    const groups = new Map<string, typeof resources>();
    for (const entry of resources) if (entry.resource.group) {
      const key = `${entry.source.key}:${entry.resource.group}`;
      groups.set(key, [...groups.get(key) ?? [], entry]);
    }
    const grouped = new Set([...groups.values()].flat());
    // Set by hand, committed through the v2 commit path; read-only without one.
    const adjust = (sourceKey: string) => opts.onV2Commit && !opts.readOnly?.() ? async (resource: { id: string }, value: number) => {
      await v2AdjustResource(c, ctx.v2, sourceKey, resource.id, value);
      ctx.render(false);
    } : undefined;
    host.replaceChildren(
      ...resources.filter(entry => !grouped.has(entry)).map(entry => vital(entry.resource.label, resourceField(entry.resource, adjust(entry.source.key)))),
      ...[...groups.values()].map(entries => vital(entries[0].resource.group!,
        resourceGroupField(entries.map(entry => entry.resource), adjust(entries[0].source.key)), 'resource-group-vital')),
      ...rows.flatMap(row => row.counters.filter(counter => !counter.cardOnly))
        .map(counter => vital(counter.label, el('output', { ariaLabel: counter.label }, counter.text))),
    );
    host.hidden = host.childElementCount === 0;
  }).catch((error: Error) => {
    errorMessage.textContent = `Automation v2 resources are unavailable: ${error.message}`;
    errorMessage.hidden = false;
    host.replaceChildren(errorMessage);
    host.hidden = false;
  });
  return host;
}

export function levelUpButton(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  if (c.testingCharacter) {
    const edit = el('button', { class: 'primary small', type: 'button' }, 'Edit testing build');
    edit.addEventListener('click', () => { void openTestingEditor(ctx.root, c, () => ctx.render()); });
    return edit;
  }
  const max = c.level >= MAX_LEVEL;
  const unfinished = c.mancer?.done === false;
  const b = el('button', { class: 'primary small', type: 'button', title: unfinished ? 'Complete character creation before leveling up' : max ? 'Maximum level reached' : `Level up to ${c.level + 1}` }, 'Level up');
  b.disabled = unfinished || max;
  b.addEventListener('click', () => { void openLevelUp(ctx.root, c, () => ctx.render()); });
  return b;
}
