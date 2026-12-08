import { describe, expect, it } from 'vitest';
import { dieShape } from '../geometry';
import { paintAlpha, paintFace, paintSurface, type FaceArt, type Paint2D } from './face-paint';
import { faceLabels, faceUvPolygon } from './look';

/** A 2D context that records the calls the painter makes. */
function recorder() {
  const calls: Array<{ op: string; args: unknown[]; fillStyle?: unknown }> = [];
  const ctx = {
    fillStyle: '' as unknown, strokeStyle: '' as unknown, lineWidth: 1, font: '', textAlign: 'start', textBaseline: 'alphabetic', lineJoin: 'miter',
    createRadialGradient: () => ({ addColorStop() {} }),
  } as Record<string, unknown>;
  for (const op of ['fillRect', 'fillText', 'strokeText', 'beginPath', 'moveTo', 'lineTo', 'closePath', 'stroke', 'save', 'restore', 'translate', 'rotate']) {
    ctx[op] = (...args: unknown[]) => { calls.push({ op, args, fillStyle: ctx.fillStyle }); };
  }
  return { ctx: ctx as unknown as Paint2D, calls };
}

function art(sides: 4 | 8 | 20, faceIndex: number, hidden = false): FaceArt {
  const shape = dieShape(sides);
  return { design: { body: '#102030', ink: '#e0f0ff', finish: 'metal' }, outline: faceUvPolygon(shape, faceIndex), labels: faceLabels(shape, faceIndex, hidden) };
}

describe('face painting', () => {
  it('paints the body, the face outline and the number in the ink colour', () => {
    const { ctx, calls } = recorder();
    paintFace(ctx, 256, art(20, 0));
    expect(calls[0]).toEqual({ op: 'fillRect', args: [0, 0, 256, 256], fillStyle: '#102030' });
    expect(calls.filter(c => c.op === 'lineTo')).toHaveLength(2);
    const text = calls.find(c => c.op === 'fillText')!;
    expect(text.args[0]).toBe(String(dieShape(20).faces[0].value));
    expect(text.fillStyle).toBe('#e0f0ff');
    expect(calls.find(c => c.op === 'translate')!.args).toEqual([128, 128]);
  });

  it('paints the face edges in the chosen edge colour, or as a dark line without one', () => {
    const strokes = (edge?: string) => {
      const { ctx, calls } = recorder();
      const plain = art(20, 0);
      const painted: string[] = [];
      const stroke = ctx.stroke as () => void;
      ctx.stroke = () => { painted.push(String(ctx.strokeStyle)); stroke.call(ctx); };
      paintFace(ctx, 256, { ...plain, design: { ...plain.design, ...edge ? { edge } : {} } });
      return { painted, calls };
    };
    expect(strokes('#c0ffee').painted[0]).toBe('#c0ffee');
    expect(strokes().painted).not.toContain('#c0ffee');
    expect(strokes().painted[0]).toBe('rgba(0,0,0,0.38)');
  });

  it('underlines a 6', () => {
    const d8 = dieShape(8);
    const { ctx, calls } = recorder();
    paintFace(ctx, 128, art(8, d8.faces.findIndex(f => f.value === 6)));
    const fs = 128 * 0.34;
    expect(calls.at(-2)).toEqual({ op: 'fillRect', args: [-fs * 0.25, fs * 0.48, fs * 0.5, fs * 0.08], fillStyle: '#e0f0ff' });
  });

  it('paints three rotated corner numbers on a d4 face, or question marks when hidden', () => {
    for (const hidden of [false, true]) {
      const { ctx, calls } = recorder();
      paintFace(ctx, 256, art(4, 1, hidden));
      const texts = calls.filter(c => c.op === 'fillText').map(c => c.args[0]);
      expect(texts).toHaveLength(3);
      if (hidden) expect(texts).toEqual(['?', '?', '?']);
      else expect(texts.every(t => ['1', '2', '3', '4'].includes(t as string))).toBe(true);
      expect(calls.filter(c => c.op === 'rotate').length).toBeGreaterThanOrEqual(2);
    }
  });

  it('paints the finish into the surface map and keeps the numbers matte and non-metallic', () => {
    const { ctx, calls } = recorder();
    paintSurface(ctx, 128, art(20, 3));
    expect(calls[0]).toEqual({ op: 'fillRect', args: [0, 0, 128, 128], fillStyle: `rgb(0,${Math.round(0.38 * 255)},${Math.round(0.85 * 255)})` });
    expect(calls.find(c => c.op === 'fillText')!.fillStyle).toBe('rgb(0,235,0)');
  });

  it('makes a glass body see-through and keeps its numbers fully opaque', () => {
    const { ctx, calls } = recorder();
    const glass = { ...art(20, 3), design: { body: '#cfd8e3', ink: '#2a3442', finish: 'glass' as const } };
    paintAlpha(ctx, 128, glass);
    const v = Math.round(0.3 * 255);
    expect(calls[0]).toEqual({ op: 'fillRect', args: [0, 0, 128, 128], fillStyle: `rgb(${v},${v},${v})` });
    expect(calls.find(c => c.op === 'fillText')!.fillStyle).toBe('rgb(255,255,255)');
  });
});
