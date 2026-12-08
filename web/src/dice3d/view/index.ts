/**
 * The 3D side of the dice tray. This module (and three.js with it) is loaded with a dynamic `import()` only while
 * 3D dice are shown or the dice design editor is open.
 */
import type { DiceView } from '../types';
import { TrayView } from './tray-view';

export { createDesignEditor, type DesignEditor } from './design-editor';

export async function createDiceView(quality: 'low' | 'high'): Promise<DiceView> {
  return new TrayView(quality);
}
