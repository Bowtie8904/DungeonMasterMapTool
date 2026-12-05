// Layout work of a rendered sheet that depends on measured sizes: the two-column masonry of card grids, the height of
// the background text areas, and the stat source tooltip, which is positioned inside the sheet's root.
import { isKey } from '../../keys';

/** Grows a background text area to its content. */
export function sizeBackgroundArea(t: HTMLTextAreaElement): void {
  if (!t.clientWidth) return;
  const borderHeight = t.offsetHeight - t.clientHeight;
  t.style.height = 'auto';
  t.style.height = `${t.scrollHeight + borderHeight}px`;
}

export class SheetLayout {
  private pending = false;
  private tooltip: HTMLElement | undefined;
  /** Watches the root, so a resized sheet lays out again. */
  private readonly rootObserver = new ResizeObserver(() => this.schedule());
  /** Watches the card grids and their cards; disconnected before each rebuild and observed again after it. */
  readonly observer = new ResizeObserver(() => this.schedule());

  /** `visible` says whether the sheet is shown; a hidden sheet does no layout work. */
  constructor(private readonly root: HTMLElement, private readonly visible: () => boolean) {
    this.rootObserver.observe(root);
  }

  /** Lays out once in the next animation frame. */
  schedule(): void {
    if (this.pending || !this.visible()) return;
    this.pending = true;
    requestAnimationFrame(() => {
      this.pending = false;
      if (!this.visible()) return;
      this.cards();
      this.root.querySelectorAll<HTMLTextAreaElement>('.bg-textarea').forEach(sizeBackgroundArea);
    });
  }

  /** Places the cards of every card grid (not list views) in one or two columns, each card under the shorter column. */
  cards(): void {
    this.root.querySelectorAll<HTMLElement>('.cards:not(.cards-list)').forEach(grid => {
      const width = grid.clientWidth;
      if (!width) return;
      const gap = 10;
      const columns = width >= 610 ? 2 : 1;
      const cardWidth = (width - gap * (columns - 1)) / columns;
      const cards = [...grid.children].filter((node): node is HTMLElement => node instanceof HTMLElement && !node.hidden);
      for (const node of cards) node.style.width = `${cardWidth}px`;
      const heights = cards.map(node => node.getBoundingClientRect().height);
      const bottoms = Array<number>(columns).fill(0);
      cards.forEach((node, i) => {
        const column = columns === 2 && bottoms[1] < bottoms[0] ? 1 : 0;
        node.style.left = `${column * (cardWidth + gap)}px`;
        node.style.top = `${bottoms[column]}px`;
        bottoms[column] += heights[i] + gap;
      });
      const height = `${Math.max(0, ...bottoms.map(bottom => bottom - gap))}px`;
      if (grid.style.height !== height) grid.style.height = height;
    });
  }

  /** Observes the elements matching `selector` (the card grids and their cards) for size changes. */
  observeCards(selector: string): void {
    this.root.querySelectorAll<HTMLElement>(selector).forEach(node => this.observer.observe(node));
  }

  /** Shows `tooltip` below `anchor` (above it when there is no room), inside the root. */
  showTooltip(tooltip: HTMLElement, anchor: HTMLElement): void {
    const root = this.root;
    this.hideTooltip();
    root.append(tooltip);
    this.tooltip = tooltip;
    const bounds = root.getBoundingClientRect();
    const box = anchor.getBoundingClientRect();
    const left = box.left - bounds.left;
    const below = box.bottom - bounds.top + 4;
    const above = box.top - bounds.top - tooltip.offsetHeight - 4;
    tooltip.style.left = `${Math.max(0, Math.min(left, root.clientWidth - tooltip.offsetWidth))}px`;
    tooltip.style.top = `${Math.max(0, Math.min(below + tooltip.offsetHeight <= root.clientHeight ? below : above, root.clientHeight - tooltip.offsetHeight))}px`;
  }

  hideTooltip(): void {
    this.tooltip?.remove();
    this.tooltip = undefined;
  }

  /** Hides the tooltip when the sheet scrolls or the player presses Escape. */
  listen(): void {
    this.root.addEventListener('scroll', () => this.hideTooltip(), true);
    this.root.addEventListener('keydown', (e) => {
      if (isKey(e, 'Escape')) this.hideTooltip();
    });
  }
}
