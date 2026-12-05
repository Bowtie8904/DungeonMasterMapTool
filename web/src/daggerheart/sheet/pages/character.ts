// The Character page: the class, heritage and other features as cards or a list, with search.
import { el } from '../../../core/dom';
import { sharedText } from '../../text-catalog';
import { Feature } from '../../data';
import { actionButtonText } from '../../engine';
import { characterFeatureGroups } from '../../feature-groups';
import { isAutomation } from '../../../automation/schema';
import { openTransformation } from '../../mancer';
import { rich } from '../../rich';
import { openTestingEditor } from '../../testing-view';
import { iconButton } from '../../../icons';
import { favoriteKey } from '../../quick-access';
import { automationSourceRow } from '../sheet-actions';
import type { SheetCtx } from '../context';
import { featureCard, hopeUseText, offersActions } from '../widgets';
import { favoriteButton, share } from '../sharing';
import { quickEntry } from '../quick-entry';
import { applyReadOnlyControls } from '../edit-controls';
import { actionRow } from '../automation-rows';
import { dicePoolBoxes } from '../dice-pools';
import { textMatches } from '../search';
import { cardViewSwitch } from './cards';

export function charPage(ctx: SheetCtx): HTMLElement {
  ctx.state.featurePage = el('div', {}, featurePanel(ctx));
  return ctx.state.featurePage;
}

export function characterFeatureCard(ctx: SheetCtx, f: Feature, children: Feature[] = [], quick = false): HTMLElement {
  const { c } = ctx;
  const use = f.hope && !offersActions(f.automation) ? () => {
    if (c.hope.on < (f.cost ?? 0)) return;
    c.hope.on -= f.cost ?? 0;
    ctx.render();
  } : undefined;
  const useButton = quick && use ? el('button', { type: 'button', class: 'small', disabled: c.hope.on < (f.cost ?? 0) }, actionButtonText(hopeUseText(f), { actor: c.name, source: f.name }, `${f.cost ?? 0} Hope`)) : undefined;
  if (useButton && use) useButton.addEventListener('click', use);
  const node = quick ? quickEntry(ctx, 'feature', f, f.source, [rich(f.text)], useButton ? [useButton] : []) : featureCard(f, use);
  const actions = actionRow(ctx, `feat:${f.name}`, f.automation, f.name);
  if (actions) node.append(actions);
  if (quick && isAutomation(f.automation) && (f.automation as { presentation?: { resourceLayout?: string } }).presentation?.resourceLayout === 'card') {
    const resources = automationSourceRow(c, ctx.v2, { automation: f.automation, label: f.name, part: 'resources', onAdjusted: () => ctx.render(false) });
    if (resources) node.append(resources.element);
  }
  if (quick) node.append(...dicePoolBoxes(ctx, f.automation).map(pool => pool.box));
  for (const child of children) {
    if (quick) {
      node.append(characterFeatureCard(ctx, child, [], true));
      continue;
    }
    const section = el('div', { class: 'feature-section' },
      el('div', { class: 'src' }, el('span', { class: 'feature-section-name' }, child.name)),
      rich(child.text));
    const childActions = actionRow(ctx, `feat:${child.name}`, child.automation, child.name);
    if (childActions) section.append(childActions);
    node.append(share(ctx, section, { category: 'feature', item: child }));
  }
  return quick ? node : share(ctx, node, { category: 'feature', item: f });
}

export function featurePanel(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const tf = el('button', { class: 'small', type: 'button', title: sharedText('sheet.character.transformationTitle') }, c.transformation ? sharedText('sheet.character.transformation', { transformation: c.transformation }) : sharedText('sheet.character.addTransformation'));
  tf.addEventListener('click', () => {
    if (!ctx.canEdit()) return;
    if (c.testingCharacter) void openTestingEditor(ctx.root, c, () => ctx.render());
    else void openTransformation(ctx.root, c, () => ctx.render());
  });
  const nodes = characterFeatureGroups(c.features, c.heritage).map(({ feature, children }) => {
    const full = characterFeatureCard(ctx, feature, children);
    if (ctx.state.featureView === 'card') return { feature, children, node: full };
    const key = favoriteKey('feature', feature);
    const details = el('details', { class: 'domain-list-row feature-list-row', open: ctx.state.expandedFeatures.has(key) });
    const chat = el('span', { class: 'list-chat' }, favoriteButton(ctx, 'feature', feature));
    if (opts.onShare) {
      const button = iconButton('chat', `Post ${feature.name} to chat`, () => opts.onShare!({ category: 'feature', item: feature }));
      button.classList.add('share-icon');
      chat.append(button);
    }
    const summary = el('summary', { class: 'domain-list-summary feature-list-summary', title: `Expand or collapse ${feature.name}` },
      el('span', { class: 'list-name' }, feature.name),
      el('span', { class: 'list-domain' }, feature.source), chat);
    summary.addEventListener('click', event => {
      if ((event.target as Element).closest('button')) event.preventDefault();
    });
    details.addEventListener('toggle', () => {
      if (details.open) ctx.state.expandedFeatures.add(key);
      else ctx.state.expandedFeatures.delete(key);
    });
    details.append(summary, full);
    return { feature, children, node: details };
  });
  const search = el('input', { class: 'feature-search', type: 'search', placeholder: 'Search name, source, text', value: ctx.state.featureQuery, ariaLabel: 'Search features' });
  search.style.width = '190px';
  const grid = el('div', { class: `cards feature-cards${ctx.state.featureView === 'list' ? ' cards-list' : ''}` }, ...nodes.map(n => n.node));
  const none = el('p', { class: 'muted' }, 'No features match the search.');
  const apply = () => {
    ctx.state.featureQuery = search.value;
    let shown = 0;
    for (const { feature, children, node } of nodes) {
      node.hidden = !textMatches([feature, ...children].map(f => `${f.name} ${f.source} ${f.text}`).join(' '), ctx.state.featureQuery);
      if (!node.hidden) shown++;
    }
    none.hidden = shown > 0 || !ctx.state.featureQuery.trim();
    ctx.layout.cards();
  };
  search.addEventListener('input', apply);
  apply();
  const viewSwitch = cardViewSwitch(ctx, ctx.state.featureView, false, 'Feature view', view => {
    ctx.state.featureView = view;
    ctx.layout.observer.disconnect();
    ctx.state.featurePage?.replaceChildren(featurePanel(ctx));
    if (opts.readOnly?.()) applyReadOnlyControls(ctx);
    ctx.root.querySelectorAll<HTMLElement>('.cards, .cards > .feat').forEach(node => ctx.layout.observer.observe(node));
    ctx.layout.cards();
  });
  return el('div', { class: 'card' },
    el('h3', { class: 'card-zone-header' }, sharedText('sheet.character.features'), el('span', { class: 'right' }, search, ...(ctx.canEdit() ? [tf] : []), viewSwitch)), grid, none);
}
