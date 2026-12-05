import { itemName, type ItemArtworkSubject } from '../item-artwork';
import { el } from '../core/dom';
import { sharedText } from './text-catalog';

export interface InventoryGrade {
  level: 1 | 2 | 3 | 4;
  label: string;
}

export function tierGrade(tier: number): InventoryGrade | undefined {
  if (tier !== 1 && tier !== 2 && tier !== 3 && tier !== 4) return undefined;
  return { level: tier, label: sharedText('inventory.grade.tier', { tier }) };
}

export function rarityGrade(rarity: unknown): InventoryGrade {
  switch (typeof rarity === 'string' ? rarity.trim().toLowerCase() : '') {
    case 'common': return { level: 1, label: sharedText('inventory.grade.rarity.common') };
    case 'uncommon': return { level: 2, label: sharedText('inventory.grade.rarity.uncommon') };
    case 'rare': return { level: 3, label: sharedText('inventory.grade.rarity.rare') };
    case 'legendary': return { level: 4, label: sharedText('inventory.grade.rarity.legendary') };
    default: return { level: 1, label: sharedText('inventory.grade.rarity.unclassified') };
  }
}

export function gradedItemName(item: ItemArtworkSubject, grade?: InventoryGrade, fallbackImage?: string): HTMLElement {
  const name = itemName(item, fallbackImage);
  if (grade) {
    name.classList.add('inventory-grade', `inventory-grade-${grade.level}`);
    name.title = grade.label;
    name.append(el('span', { class: 'inventory-grade-label' }, ` (${grade.label})`));
  }
  return name;
}
