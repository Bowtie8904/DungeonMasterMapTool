/**
 * The 3D side of the dice tray. This module (and three.js with it) is loaded with a dynamic `import()` only while
 * 3D dice are shown or the dice design editor is open. Implemented in the view task.
 */
import type { DiceDesigns, DiceView } from '../types';

export async function createDiceView(_quality: 'low' | 'high'): Promise<DiceView> {
  throw new Error('dice view not implemented yet');
}

/** The "My dice" editor: preview of the Hope, Fear and other dice, presets, colours and finish. */
export interface DesignEditor { readonly element: HTMLElement; setDesigns(designs: DiceDesigns): void; dispose(): void }

export function createDesignEditor(_opts: { designs: DiceDesigns; onChange(designs: DiceDesigns): void }): DesignEditor {
  throw new Error('dice design editor not implemented yet');
}
