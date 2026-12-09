/**
 * Paints the two textures of a die face on 2D canvases: the printed colours (body, subtle shading, face edge, numbers)
 * and a roughness/metalness map (green = roughness, blue = metalness) that keeps the numbers matte and non-metallic,
 * so a number never mirrors a light even on a shiny die.
 */
import { FINISH, NUMBER_ROUGHNESS, type FaceLabel } from './look';
import { numberFont } from './fonts';
import type { DieDesign } from '../types';

/** The part of a 2D canvas context the painter uses. */
export type Paint2D = Pick<CanvasRenderingContext2D, 'fillRect' | 'fillText' | 'strokeText' | 'beginPath' | 'moveTo' | 'lineTo'
  | 'closePath' | 'stroke' | 'save' | 'restore' | 'translate' | 'rotate' | 'createRadialGradient' | 'measureText'>
  & { fillStyle: CanvasRenderingContext2D['fillStyle']; strokeStyle: CanvasRenderingContext2D['strokeStyle']; lineWidth: number;
    font: string; textAlign: CanvasTextAlign; textBaseline: CanvasTextBaseline; lineJoin: CanvasLineJoin };

/**
 * What a face shows. `textured`: the canvas already holds the body (a generated texture), so it is not filled first.
 * `smooth`: no face edges (a coin's rim, one round band); `innerRim`: a raised ring inside the outline (a coin's cap).
 */
export interface FaceArt {
  design: DieDesign; outline: Array<[number, number]>; labels: FaceLabel[]; textured?: boolean; smooth?: boolean; innerRim?: boolean;
}

/** The outline traced again, shrunk towards the face centre by `k` (a coin's inner rim). */
function innerOutline(ctx: Paint2D, n: number, art: FaceArt, k: number): void {
  ctx.beginPath();
  art.outline.forEach(([u, v], i) => {
    const x = (0.5 + (u - 0.5) * k) * n, y = (1 - (0.5 + (v - 0.5) * k)) * n;
    if (i) ctx.lineTo(x, y); else ctx.moveTo(x, y);
  });
  ctx.closePath();
}

/** Draws each label at its place and angle; `draw` paints the text at the origin, size `fs` pixels. */
function eachLabel(ctx: Paint2D, n: number, art: FaceArt, draw: (label: FaceLabel, fs: number) => void): void {
  for (const label of art.labels) {
    let fs = n * label.size;
    ctx.save();
    ctx.translate(label.u * n, (1 - label.v) * n);
    if (label.angle) ctx.rotate(label.angle);
    ctx.font = numberFont(art.design.font, fs);
    if (label.maxWidth) {
      // Text wider than it may be (a coin's long word) is drawn smaller until it fits.
      const width = ctx.measureText(label.text).width, max = label.maxWidth * n;
      if (width > max) { fs *= max / width; ctx.font = numberFont(art.design.font, fs); }
    }
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.lineJoin = 'round';
    ctx.lineWidth = fs * 0.12;
    draw(label, fs);
    ctx.restore();
  }
}

/** The bar under a 6 or a 9, so they can be told apart. */
function underline(ctx: Paint2D, label: FaceLabel, fs: number): void {
  if (label.underline) ctx.fillRect(-fs * 0.25, fs * 0.48, fs * 0.5, fs * 0.08);
}

/** The colour texture of a face on an `n` × `n` canvas. */
export function paintFace(ctx: Paint2D, n: number, art: FaceArt): void {
  if (!art.textured) {
    ctx.fillStyle = art.design.body;
    ctx.fillRect(0, 0, n, n);
  }
  const shade = ctx.createRadialGradient(n / 2, n / 2, n * 0.05, n / 2, n / 2, n * 0.6);
  shade.addColorStop(0, 'rgba(255,255,255,0.10)');
  shade.addColorStop(1, 'rgba(0,0,0,0.20)');
  ctx.fillStyle = shade;
  ctx.fillRect(0, 0, n, n);
  if (art.innerRim) {
    // A coin's raised inner rim: a dark groove with a light ridge beside it, inside the edge.
    innerOutline(ctx, n, art, 0.8);
    ctx.strokeStyle = 'rgba(0,0,0,0.30)';
    ctx.lineWidth = n * 0.035;
    ctx.stroke();
    innerOutline(ctx, n, art, 0.84);
    ctx.strokeStyle = 'rgba(255,255,255,0.22)';
    ctx.lineWidth = n * 0.015;
    ctx.stroke();
  }
  if (art.smooth) return;
  ctx.beginPath();
  art.outline.forEach(([u, v], i) => (i ? ctx.lineTo(u * n, (1 - v) * n) : ctx.moveTo(u * n, (1 - v) * n)));
  ctx.closePath();
  if (art.design.edge) {
    // A chosen edge colour: a band along the face's edges (half of the line lies outside the face), then a thin shade
    // where two faces meet.
    ctx.strokeStyle = art.design.edge;
    ctx.lineWidth = n * 0.1;
    ctx.stroke();
    ctx.strokeStyle = 'rgba(0,0,0,0.25)';
    ctx.lineWidth = n * 0.02;
    ctx.stroke();
  } else {
    ctx.strokeStyle = 'rgba(0,0,0,0.38)';
    ctx.lineWidth = n * 0.04;
    ctx.stroke();
  }
  ctx.strokeStyle = 'rgba(255,255,255,0.16)';
  ctx.lineWidth = n * 0.012;
  ctx.stroke();
  eachLabel(ctx, n, art, (label, fs) => {
    const y = fs * 0.04;
    ctx.strokeStyle = 'rgba(0,0,0,0.30)';
    ctx.strokeText(label.text, 0, y);
    ctx.fillStyle = art.design.ink;
    ctx.fillText(label.text, 0, y);
    underline(ctx, label, fs);
  });
}

/**
 * The alpha map of a see-through face (green channel): the body at its finish's alpha, the face edges more opaque (glass
 * edges catch the light), the numbers fully opaque.
 */
export function paintAlpha(ctx: Paint2D, n: number, art: FaceArt): void {
  const finish = FINISH[art.design.finish];
  const grey = (a: number) => { const v = Math.round(a * 255); return `rgb(${v},${v},${v})`; };
  ctx.fillStyle = grey(finish.body);
  ctx.fillRect(0, 0, n, n);
  ctx.beginPath();
  art.outline.forEach(([u, v], i) => (i ? ctx.lineTo(u * n, (1 - v) * n) : ctx.moveTo(u * n, (1 - v) * n)));
  ctx.closePath();
  ctx.strokeStyle = grey(finish.edge);
  ctx.lineWidth = n * 0.05;
  ctx.stroke();
  eachLabel(ctx, n, art, (label, fs) => {
    const y = fs * 0.04;
    ctx.fillStyle = ctx.strokeStyle = grey(1);
    ctx.strokeText(label.text, 0, y);
    ctx.fillText(label.text, 0, y);
    underline(ctx, label, fs);
  });
}

/** The roughness/metalness texture of a face: the finish everywhere except the matte, non-metallic numbers. */
export function paintSurface(ctx: Paint2D, n: number, art: FaceArt): void {
  const finish = FINISH[art.design.finish];
  ctx.fillStyle = `rgb(0,${Math.round(finish.roughness * 255)},${Math.round(finish.metalness * 255)})`;
  ctx.fillRect(0, 0, n, n);
  eachLabel(ctx, n, art, (label, fs) => {
    const y = fs * 0.04;
    ctx.fillStyle = ctx.strokeStyle = `rgb(0,${NUMBER_ROUGHNESS},0)`;
    ctx.strokeText(label.text, 0, y);
    ctx.fillText(label.text, 0, y);
    underline(ctx, label, fs);
  });
}
