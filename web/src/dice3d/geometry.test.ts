import { describe, expect, it } from 'vitest';
import { TRAY_SIDES } from './constants';
import { dieShape, readDie, rotate, type Vec3 } from './geometry';

const dot = (a: Vec3, b: Vec3) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];

/** The rotation that turns die-space `from` (unit) to straight up. */
function upRotation(from: Vec3): [number, number, number, number] {
  const to: Vec3 = [0, 1, 0];
  const c = dot(from, to);
  if (c < -0.999999) return [1, 0, 0, 0];
  const axis: Vec3 = [from[1] * to[2] - from[2] * to[1], from[2] * to[0] - from[0] * to[2], from[0] * to[1] - from[1] * to[0]];
  const w = 1 + c, n = Math.hypot(axis[0], axis[1], axis[2], w);
  return [axis[0] / n, axis[1] / n, axis[2] / n, w / n];
}

describe('tray dice', () => {
  it.each(TRAY_SIDES.filter(s => s > 4))('d%i has one face per side, numbered 1 to n, opposite faces adding to n + 1', sides => {
    const shape = dieShape(sides);
    expect(shape.faces).toHaveLength(sides);
    expect(shape.faces.map(f => f.value).sort((a, b) => a - b)).toEqual(Array.from({ length: sides }, (_, i) => i + 1));
    for (const f of shape.faces) {
      const opposite = shape.faces.reduce((a, b) => (dot(b.normal, f.normal) < dot(a.normal, f.normal) ? b : a));
      expect(f.value + opposite.value).toBe(sides + 1);
    }
  });

  it.each(TRAY_SIDES.filter(s => s > 4))('d%i reads the face that points up', sides => {
    const shape = dieShape(sides);
    for (const f of shape.faces) {
      const read = readDie(shape, upRotation(f.normal));
      expect(read.value).toBe(f.value);
      expect(read.up).toBeCloseTo(1, 6);
    }
  });

  it('d4 reads the vertex that points up', () => {
    const shape = dieShape(4);
    expect(shape.faces).toHaveLength(4);
    shape.vertices.forEach((v, i) => {
      const n = Math.hypot(...v);
      const read = readDie(shape, upRotation([v[0] / n, v[1] / n, v[2] / n]));
      expect(read.value).toBe(shape.vertexValues![i]);
      expect(read.up).toBeCloseTo(1, 6);
    });
  });

  it('d2 is a round coin: caps 1 (up) and 2 (down), a rim of 24 faces without values', () => {
    const shape = dieShape(2);
    expect(shape.faces).toHaveLength(26);
    const caps = shape.faces.filter(f => f.value);
    expect(caps.map(f => [f.value, f.normal[1]])).toEqual(expect.arrayContaining([[1, 1], [2, -1]]));
    expect(caps).toHaveLength(2);
    for (const f of shape.faces.filter(f => !f.value)) expect(Math.abs(f.normal[1])).toBeLessThan(1e-9);
    for (const v of shape.vertices) expect(Math.hypot(v[0], v[2])).toBeCloseTo(0.95, 6);
  });

  it('d2 reads the cap that points up; on its edge it leans (cocked) whatever cap it reads', () => {
    const shape = dieShape(2);
    for (const value of [1, 2]) {
      const cap = shape.faces.find(f => f.value === value)!;
      expect(readDie(shape, upRotation(cap.normal))).toEqual({ value, up: expect.closeTo(1, 6) });
    }
    const rim = shape.faces.find(f => !f.value)!;
    const onEdge = readDie(shape, upRotation(rim.normal));
    expect([1, 2]).toContain(onEdge.value);
    expect(onEdge.up).toBeLessThan(0.01);
  });

  it('winds every face counter-clockwise seen from outside, with x cross y along the normal', () => {
    for (const sides of TRAY_SIDES) {
      for (const f of dieShape(sides).faces) {
        const [a, b, c] = f.idx.map(i => dieShape(sides).vertices[i]);
        const ab: Vec3 = [b[0] - a[0], b[1] - a[1], b[2] - a[2]], ac: Vec3 = [c[0] - a[0], c[1] - a[1], c[2] - a[2]];
        const n: Vec3 = [ab[1] * ac[2] - ab[2] * ac[1], ab[2] * ac[0] - ab[0] * ac[2], ab[0] * ac[1] - ab[1] * ac[0]];
        expect(dot(n, f.normal)).toBeGreaterThan(0);
        const xy: Vec3 = [f.x[1] * f.y[2] - f.x[2] * f.y[1], f.x[2] * f.y[0] - f.x[0] * f.y[2], f.x[0] * f.y[1] - f.x[1] * f.y[0]];
        expect(dot(xy, f.normal)).toBeCloseTo(1, 6);
      }
    }
  });

  it('a tilted die reports how far it leans', () => {
    const shape = dieShape(6);
    const s = Math.sin(Math.PI / 8), c = Math.cos(Math.PI / 8);
    expect(readDie(shape, [s, 0, 0, c]).up).toBeCloseTo(Math.cos(Math.PI / 4), 6);
    expect(rotate([0, 1, 0], [0, 0, 0, 1])).toEqual([0, 1, 0]);
  });
});
