import type { FogState, FogVisibilityArea } from '../../fogstate';
import type { GameState } from '../../protocol';
import type { Viewport } from '../camera';

/** The fog bitmap over the fog grid; everything outside the grid is unknown and drawn black. */
export function drawFog(ctx: CanvasRenderingContext2D, s: GameState, viewport: Viewport, fog: FogState,
  visibilityAreas: FogVisibilityArea[]): void {
  const grid = fog.grid;
  const v = s.view;
  if (v?.fogEnabled === false) return;
  const soft = v?.fogSoftness ?? 0;
  const bmp = fog.bitmap({
    softCells: grid && soft > 0 ? (soft * s.grid.pixelsPerCell * 0.5) / grid.cellSize : 0,
    fade: v?.fogFade ? { reveal: v.fogRevealSeconds ?? 0.5, hide: v.fogHideSeconds ?? 0.5 } : undefined,
    nowMs: performance.now(),
    visibilityAreas,
  });
  if (!grid || !bmp) return;
  ctx.save();
  viewport.world(ctx);
  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(bmp, grid.originX, grid.originY, grid.cols * grid.cellSize, grid.rows * grid.cellSize);
  // Outside the fog grid nothing is known.
  const big = 1e7;
  ctx.beginPath();
  ctx.rect(-big, -big, big * 2, big * 2);
  ctx.rect(grid.originX, grid.originY, grid.cols * grid.cellSize, grid.rows * grid.cellSize);
  ctx.fillStyle = '#000';
  ctx.fill('evenodd');
  ctx.restore();
}
