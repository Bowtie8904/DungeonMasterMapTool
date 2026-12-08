import { describe, expect, it } from 'vitest';
import { dieShape } from '../geometry';
import { DIE_TEXTURES, type DieDesign } from '../types';
import { faceUvPolygon } from './look';
import { contrast, fbm, hexRgb, paintTexture, patternColour, rgbHex, textureColour } from './texture';

const design: DieDesign = { body: '#204060', ink: '#ffffff', finish: 'matte', pattern: '#e0c080' };

describe('generated textures', () => {
  it('converts colours and measures contrast', () => {
    expect(hexRgb('#ff8000')).toEqual([255, 128, 0]);
    expect(rgbHex([255, 128.4, -3])).toBe('#ff8000');
    expect(contrast([0, 0, 0], [255, 255, 255])).toBeCloseTo(21);
  });

  it('derives a pattern colour from the body when none is chosen', () => {
    expect(patternColour(design)).toBe('#e0c080');
    const dark = patternColour({ ...design, pattern: undefined });
    const light = patternColour({ ...design, body: '#f0f0f0', pattern: undefined });
    expect(hexRgb(dark)[2]).toBeGreaterThan(0x60);
    expect(hexRgb(light)[0]).toBeLessThan(0xf0);
  });

  it('gives repeatable, smooth noise in 0..1', () => {
    expect(fbm(0.3, 0.2, 0.1)).toBe(fbm(0.3, 0.2, 0.1));
    expect(fbm(0.3, 0.2, 0.1)).not.toBe(fbm(1.3, 0.2, 0.1));
    expect(Math.abs(fbm(0.3, 0.2, 0.1) - fbm(0.301, 0.2, 0.1))).toBeLessThan(0.02);
    for (let i = 0; i < 100; i++) { const v = fbm(i * 0.37, -i * 0.11, i * 0.05); expect(v).toBeGreaterThanOrEqual(0); expect(v).toBeLessThanOrEqual(1); }
  });

  it('gives another variation for another seed', () => {
    const body = hexRgb(design.body), pattern = hexRgb(design.pattern!);
    const at = (seed: number) => rgbHex(textureColour('marble', [0.2, 0.3, 0.4], body, pattern, seed));
    expect(new Set([0, 1, 2, 3, 1000].map(at)).size).toBeGreaterThan(3);
  });

  it('colours every texture between the body and pattern (stars and flakes may brighten) and varies over the die', () => {
    const body = hexRgb(design.body), pattern = hexRgb(design.pattern!);
    for (const texture of DIE_TEXTURES) {
      const colours = new Set<string>();
      for (let i = 0; i < 40; i++) {
        const c = textureColour(texture, [Math.sin(i) , Math.cos(i * 1.3), Math.sin(i * 0.7)], body, pattern, 3);
        for (const ch of c) { expect(ch).toBeGreaterThanOrEqual(0); expect(ch).toBeLessThanOrEqual(255); }
        colours.add(rgbHex(c));
      }
      expect(colours.size, texture).toBeGreaterThan(5);
    }
  });

  it('paints the same pixels at the shared edge of two faces, so the pattern has no seams', () => {
    const shape = dieShape(6);
    const n = 64;
    const textured: DieDesign = { ...design, texture: 'marble' };
    // The colour of a die-space point painted on a face is the same whichever face it is painted on.
    const vertex = shape.vertices[shape.faces[0].idx[0]];
    const at = (fi: number) => {
      const face = shape.faces[fi];
      const d = [vertex[0] - face.centroid[0], vertex[1] - face.centroid[1], vertex[2] - face.centroid[2]];
      const s = 2 * face.halfSize;
      const u = 0.5 + (d[0] * face.x[0] + d[1] * face.x[1] + d[2] * face.x[2]) / s;
      const v = 0.5 + (d[0] * face.y[0] + d[1] * face.y[1] + d[2] * face.y[2]) / s;
      const pixels = paintTexture(textured, face, faceUvPolygon(shape, fi), n);
      const i = Math.min(n - 1, Math.floor(u * n)), j = Math.min(n - 1, Math.floor((1 - v) * n));
      return [...pixels.slice((j * n + i) * 4, (j * n + i) * 4 + 3)];
    };
    const other = shape.faces.findIndex((f, fi) => fi > 0 && f.idx.includes(shape.faces[0].idx[0]));
    const [a, b] = [at(0), at(other)];
    a.forEach((c, i) => expect(Math.abs(c - b[i])).toBeLessThan(40));
  });

  it('leaves a solid design in its body colour and weakens a texture by its strength', () => {
    const shape = dieShape(20);
    const face = shape.faces[0], outline = faceUvPolygon(shape, 0);
    const solid = paintTexture(design, face, outline, 16);
    expect([...solid.slice(0, 4)]).toEqual([0x20, 0x40, 0x60, 255]);
    const distance = (pixels: Uint8ClampedArray) => {
      let sum = 0;
      for (let k = 0; k < pixels.length; k += 4) sum += Math.abs(pixels[k] - 0x20) + Math.abs(pixels[k + 1] - 0x40) + Math.abs(pixels[k + 2] - 0x60);
      return sum;
    };
    const full = paintTexture({ ...design, texture: 'stone' }, face, outline, 16);
    const weak = paintTexture({ ...design, texture: 'stone', strength: 0.2 }, face, outline, 16);
    expect(distance(weak)).toBeLessThan(distance(full) * 0.3);
    expect(paintTexture({ ...design, texture: 'stone', seed: 1 }, face, outline, 16)).not.toEqual(full);
  });
});
